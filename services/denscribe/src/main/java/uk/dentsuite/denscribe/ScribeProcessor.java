package uk.dentsuite.denscribe;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.quarkus.runtime.ShutdownEvent;
import io.quarkus.runtime.StartupEvent;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;

import java.sql.SQLException;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 * Runs transcription and note drafting off the request thread. Work survives a restart: anything
 * left in PROCESSING is picked up again at startup, and an existing transcript is reused rather
 * than sending the audio to the transcription service twice.
 */
@ApplicationScoped
public class ScribeProcessor {
    private static final Logger LOG = Logger.getLogger(ScribeProcessor.class);

    @Inject
    ScribeRepository repository;
    @Inject
    AudioVault audioVault;
    @Inject
    Providers providers;
    @Inject
    ObjectMapper json;

    @ConfigProperty(name = "denscribe.processing.threads")
    int threads;

    private ExecutorService executor;

    void start(@Observes StartupEvent event) {
        executor = Executors.newFixedThreadPool(Math.max(1, threads), runnable -> {
            Thread thread = new Thread(runnable, "denscribe-processor");
            thread.setDaemon(true);
            return thread;
        });
        try {
            List<UUID> pending = repository.processing();
            if (!pending.isEmpty()) {
                LOG.infof("Resuming %d recording(s) left in processing.", pending.size());
                pending.forEach(this::submit);
            }
        } catch (SQLException exception) {
            LOG.error("Could not resume recordings left in processing.", exception);
        }
    }

    void stop(@Observes ShutdownEvent event) throws InterruptedException {
        if (executor != null) {
            executor.shutdownNow();
            executor.awaitTermination(10, TimeUnit.SECONDS);
        }
    }

    public void submit(UUID recordingId) {
        executor.submit(() -> process(recordingId));
    }

    void process(UUID recordingId) {
        try {
            ScribeRepository.Recording recording = repository.find(recordingId);
            if (recording == null || !"PROCESSING".equals(recording.status())) {
                return;
            }
            Languages.Language language = Languages.orDefault(recording.language());
            List<Utterance> utterances = repository.transcript(recordingId);
            if (utterances == null) {
                if (recording.audioPath() == null) {
                    throw new ScribeException("The recording is no longer available. Record the appointment again.");
                }
                byte[] audio = audioVault.read(recordingId.toString(), recording.audioPath());
                Transcriber transcriber = providers.transcriber();
                Transcriber.Result result = transcriber.transcribe(audio, recording.audioContentType(), language);
                utterances = result.utterances();
                repository.saveTranscript(recordingId, transcriber.name(), utterances, result.durationSeconds());
            }
            if (utterances.isEmpty()) {
                throw new ScribeException("No speech was found in the recording. Check the microphone and record again.");
            }

            NoteWriter writer = providers.noteWriter();
            NoteWriter.Draft draft = writer.write(utterances, language);
            Set<String> ids = utterances.stream().map(Utterance::id).collect(Collectors.toSet());
            repository.saveDraft(recordingId, writer.name(), draft.model(),
                    ClinicalNote.normalise(json, draft.note(), ids));
        } catch (ScribeException exception) {
            LOG.errorf(exception, "Den Scribe processing failed for recording %s.", recordingId);
            fail(recordingId, exception.getMessage());
        } catch (Exception exception) {
            LOG.errorf(exception, "Den Scribe processing failed unexpectedly for recording %s.", recordingId);
            fail(recordingId, "The note could not be drafted. Try again.");
        }
    }

    private void fail(UUID recordingId, String message) {
        try {
            repository.markFailed(recordingId, message);
        } catch (SQLException exception) {
            LOG.errorf(exception, "Could not record the failure of recording %s.", recordingId);
        }
    }
}
