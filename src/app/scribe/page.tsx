"use client";

import { useCallback, useEffect, useRef, useState } from "react";
import { usePracticeContext } from "../../components/PracticeContext";
import { LevelMeter, MicrophoneCheck } from "../../components/ScribeMicrophone";
import { getKeycloak, initializeKeycloak } from "../../lib/keycloak";
import { microphoneConstraints, readStoredMicrophone, storeMicrophone, useMicrophones } from "../../lib/microphone";
import {
  type NoteEntry,
  type ScribeNote,
  type SectionKey,
  NEEDS_CHECKING_LABEL,
  NOTE_SECTIONS,
  SURFACES,
  isToothField,
  noteAsText,
  noteOutline,
  speakerName,
} from "../../lib/scribe-note";
import { downloadNoteAsWord } from "../../lib/scribe-word";

const apiBase = process.env.NEXT_PUBLIC_DENSCRIBE_API_URL ?? "http://localhost:8086";

type Status = "AWAITING_AUDIO" | "PROCESSING" | "REVIEW" | "APPROVED" | "DISCARDED" | "FAILED";

type Utterance = { id: string; speaker: number; start: number; end: number; text: string };

type Recording = {
  id: string;
  status: Status;
  language: string;
  createdAt: string;
  durationSeconds: number | null;
  failureMessage: string | null;
  transcript: Utterance[] | null;
  transcriptProvider: string | null;
  note: ScribeNote | null;
  noteProvider: string | null;
  approvedAt: string | null;
};

type Summary = { id: string; status: Status; language: string; createdAt: string; durationSeconds: number | null; preview: string | null };

type LanguageOption = { code: string; label: string };

const LANGUAGE_STORAGE_KEY = "denscribe.language";
const ENGLISH = "en-GB";

function readStoredLanguage() {
  try {
    return window.localStorage.getItem(LANGUAGE_STORAGE_KEY);
  } catch {
    return null;
  }
}

function storeLanguage(code: string) {
  try {
    window.localStorage.setItem(LANGUAGE_STORAGE_KEY, code);
  } catch {
    // Remembering the choice is a convenience only.
  }
}

type Access = "checking" | "allowed" | "denied";

class ApiError extends Error {
  constructor(
    message: string,
    readonly status: number,
  ) {
    super(message);
  }
}

const primaryButton =
  "min-h-11 rounded-lg bg-rose-700 px-4 py-2 text-sm font-semibold text-white hover:bg-rose-800 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-rose-700 disabled:cursor-not-allowed disabled:opacity-60";
const secondaryButton =
  "min-h-11 rounded-lg border border-slate-300 bg-white px-4 py-2 text-sm font-semibold text-slate-700 hover:bg-slate-50 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-rose-700 disabled:cursor-not-allowed disabled:opacity-60";

const statusLabels: Record<Status, string> = {
  AWAITING_AUDIO: "Not uploaded",
  PROCESSING: "Drafting",
  REVIEW: "Ready to review",
  APPROVED: "Approved",
  DISCARDED: "Discarded",
  FAILED: "Failed",
};

function preferredAudioType() {
  const candidates = ["audio/webm;codecs=opus", "audio/ogg;codecs=opus", "audio/mp4", "audio/webm"];
  return candidates.find((type) => typeof MediaRecorder !== "undefined" && MediaRecorder.isTypeSupported(type)) ?? "";
}

function clock(seconds: number) {
  const whole = Math.max(0, Math.round(seconds));
  return `${Math.floor(whole / 60)}:${String(whole % 60).padStart(2, "0")}`;
}

function when(value: string) {
  return new Date(value).toLocaleString("en-GB", { dateStyle: "medium", timeStyle: "short" });
}

export default function ScribePage() {
  const { selectedPracticeId, canSelectPractice } = usePracticeContext();
  const [access, setAccess] = useState<Access>("checking");
  const [message, setMessage] = useState("");
  const [recent, setRecent] = useState<Summary[]>([]);
  const [recording, setRecording] = useState<Recording | null>(null);
  const [note, setNote] = useState<ScribeNote | null>(null);
  const [dirty, setDirty] = useState(false);
  const [busy, setBusy] = useState(false);
  const [consent, setConsent] = useState(false);
  const [checkedFlags, setCheckedFlags] = useState(false);
  const [capturing, setCapturing] = useState(false);
  const [elapsed, setElapsed] = useState(0);
  const [highlight, setHighlight] = useState<string[]>([]);
  const [copied, setCopied] = useState(false);
  const [downloading, setDownloading] = useState(false);
  const fullNoteRef = useRef<HTMLDialogElement>(null);
  const [languages, setLanguages] = useState<LanguageOption[]>([{ code: ENGLISH, label: "English (UK)" }]);
  const [language, setLanguage] = useState(ENGLISH);
  const [providers, setProviders] = useState<{ transcription: string; notes: string } | null>(null);
  const { microphones, refresh: refreshMicrophones } = useMicrophones();
  const [microphoneId, setMicrophoneId] = useState("");
  const [liveStream, setLiveStream] = useState<MediaStream | null>(null);
  // Local copy of the last recording so the dentist can listen back; never uploaded twice, freed on reset.
  const [playback, setPlayback] = useState<{ recordingId: string; url: string } | null>(null);

  const recorderRef = useRef<MediaRecorder | null>(null);
  const streamRef = useRef<MediaStream | null>(null);
  const chunksRef = useRef<Blob[]>([]);
  const timerRef = useRef<ReturnType<typeof setInterval> | null>(null);
  const transcriptRef = useRef<HTMLOListElement | null>(null);

  const practiceId = selectedPracticeId ?? "";

  const request = useCallback(async (path: string, init?: RequestInit): Promise<unknown> => {
    await initializeKeycloak();
    const keycloak = getKeycloak();
    await keycloak.updateToken(30);
    const headers = new Headers(init?.headers);
    headers.set("Authorization", `Bearer ${keycloak.token}`);
    if (init?.body && !headers.has("Content-Type")) headers.set("Content-Type", "application/json");
    const response = await fetch(`${apiBase}/api/v1/scribe${path}`, { ...init, headers });
    const text = await response.text();
    const body = text ? JSON.parse(text) : null;
    if (!response.ok) {
      throw new ApiError((body as { message?: string } | null)?.message ?? "Den Scribe could not complete that.", response.status);
    }
    return body;
  }, []);

  const loadRecent = useCallback(async () => {
    if (canSelectPractice && !practiceId) return;
    try {
      const list = (await request(`/recordings?practiceId=${encodeURIComponent(practiceId)}`)) as Summary[];
      setRecent(list);
      setAccess("allowed");
    } catch (error) {
      if (error instanceof ApiError && error.status === 403) {
        setAccess("denied");
        setMessage(error.message);
      } else {
        setAccess("allowed");
        setMessage(error instanceof Error ? error.message : "Recordings could not be loaded.");
      }
    }
  }, [canSelectPractice, practiceId, request]);

  useEffect(() => {
    setRecording(null);
    setNote(null);
    setMessage("");
    void loadRecent();
  }, [loadRecent]);

  useEffect(() => {
    let active = true;
    request("/config")
      .then((body) => {
        const result = body as {
          defaultLanguage: string;
          languages: LanguageOption[];
          transcriptionProvider: string;
          notesProvider: string;
        };
        if (!active) return;
        setProviders({ transcription: result.transcriptionProvider, notes: result.notesProvider });
        if (result.languages.length === 0) return;
        setLanguages(result.languages);
        const stored = readStoredLanguage();
        setLanguage(result.languages.some((option) => option.code === stored) ? (stored as string) : result.defaultLanguage);
      })
      .catch(() => {
        // English remains available if the settings cannot be loaded.
      });
    return () => {
      active = false;
    };
  }, [request]);

  useEffect(() => {
    setMicrophoneId(readStoredMicrophone());
  }, []);

  // If the remembered microphone is unplugged, fall back to the system default.
  useEffect(() => {
    if (microphoneId && microphones.length > 0 && !microphones.some((microphone) => microphone.deviceId === microphoneId)) {
      setMicrophoneId("");
    }
  }, [microphones, microphoneId]);

  useEffect(
    () => () => {
      if (playback) URL.revokeObjectURL(playback.url);
    },
    [playback],
  );

  const languageLabel = useCallback(
    (code: string) => languages.find((option) => option.code === code)?.label ?? code,
    [languages],
  );

  const show = useCallback((next: Recording) => {
    setRecording(next);
    setNote(next.note);
    setDirty(false);
    setCheckedFlags(false);
    setHighlight([]);
  }, []);

  // Poll while the note is being drafted.
  useEffect(() => {
    if (recording?.status !== "PROCESSING") return;
    const id = recording.id;
    const timer = setInterval(async () => {
      try {
        const next = (await request(`/recordings/${id}`)) as Recording;
        if (next.status !== "PROCESSING") {
          show(next);
          void loadRecent();
        }
      } catch (error) {
        setMessage(error instanceof Error ? error.message : "Progress could not be checked.");
      }
    }, 2000);
    return () => clearInterval(timer);
  }, [recording?.status, recording?.id, request, show, loadRecent]);

  const releaseMicrophone = useCallback(() => {
    for (const track of streamRef.current?.getTracks() ?? []) track.stop();
    streamRef.current = null;
    setLiveStream(null);
    if (timerRef.current) clearInterval(timerRef.current);
    timerRef.current = null;
  }, []);

  useEffect(() => releaseMicrophone, [releaseMicrophone]);

  useEffect(() => {
    if (!capturing && !dirty) return;
    const warn = (event: BeforeUnloadEvent) => event.preventDefault();
    window.addEventListener("beforeunload", warn);
    return () => window.removeEventListener("beforeunload", warn);
  }, [capturing, dirty]);

  async function startRecording() {
    setMessage("");
    if (!consent) {
      setMessage("Confirm the patient has agreed to the appointment being recorded.");
      return;
    }
    if (!navigator.mediaDevices?.getUserMedia || typeof MediaRecorder === "undefined") {
      setMessage("This browser cannot record audio. Use a current version of Chrome, Edge, Firefox or Safari.");
      return;
    }
    setBusy(true);
    try {
      const stream = await navigator.mediaDevices.getUserMedia(microphoneConstraints(microphoneId));
      streamRef.current = stream;
      setLiveStream(stream);
      void refreshMicrophones();
      const created = (await request("/recordings", {
        method: "POST",
        body: JSON.stringify({ practiceId, consentConfirmed: true, language }),
      })) as { id: string };
      const type = preferredAudioType();
      const recorder = new MediaRecorder(stream, type ? { mimeType: type } : undefined);
      chunksRef.current = [];
      recorder.ondataavailable = (event) => {
        if (event.data.size > 0) chunksRef.current.push(event.data);
      };
      recorder.start(1000);
      recorderRef.current = recorder;
      setRecording({
        id: created.id,
        status: "AWAITING_AUDIO",
        language,
        createdAt: new Date().toISOString(),
        durationSeconds: null,
        failureMessage: null,
        transcript: null,
        transcriptProvider: null,
        note: null,
        noteProvider: null,
        approvedAt: null,
      });
      setNote(null);
      setElapsed(0);
      timerRef.current = setInterval(() => setElapsed((seconds) => seconds + 1), 1000);
      setCapturing(true);
    } catch (error) {
      releaseMicrophone();
      setMessage(
        error instanceof DOMException && error.name === "NotAllowedError"
          ? "Microphone access was blocked. Allow the microphone for this site and try again."
          : error instanceof DOMException && error.name === "OverconstrainedError"
            ? "The chosen microphone is not connected. Choose another microphone."
          : error instanceof Error
            ? error.message
            : "Recording could not start.",
      );
    } finally {
      setBusy(false);
    }
  }

  async function stopRecording() {
    const recorder = recorderRef.current;
    if (!recorder || !recording) return;
    setBusy(true);
    const stopped = new Promise<void>((resolve) => {
      recorder.onstop = () => resolve();
    });
    recorder.stop();
    await stopped;
    releaseMicrophone();
    setCapturing(false);
    recorderRef.current = null;
    const contentType = (recorder.mimeType || "audio/webm").split(";")[0];
    const audio = new Blob(chunksRef.current, { type: contentType });
    chunksRef.current = [];
    setPlayback({ recordingId: recording.id, url: URL.createObjectURL(audio) });
    try {
      const next = (await request(`/recordings/${recording.id}/audio`, {
        method: "POST",
        headers: { "Content-Type": contentType },
        body: audio,
      })) as Recording;
      setRecording(next);
      setConsent(false);
      void loadRecent();
    } catch (error) {
      setMessage(error instanceof Error ? error.message : "The recording could not be uploaded.");
      setRecording(null);
    } finally {
      setBusy(false);
    }
  }

  async function open(id: string) {
    if (dirty && !window.confirm("Leave this note without saving your changes?")) return;
    setMessage("");
    try {
      show((await request(`/recordings/${id}`)) as Recording);
    } catch (error) {
      setMessage(error instanceof Error ? error.message : "The recording could not be opened.");
    }
  }

  async function act(path: string, body: unknown, done: string) {
    if (!recording) return;
    setBusy(true);
    setMessage("");
    try {
      const next = (await request(`/recordings/${recording.id}${path}`, {
        method: path === "/note" ? "PUT" : "POST",
        body: body === undefined ? undefined : JSON.stringify(body),
      })) as Recording;
      show(next);
      setMessage(done);
      void loadRecent();
    } catch (error) {
      setMessage(error instanceof Error ? error.message : "That could not be completed.");
    } finally {
      setBusy(false);
    }
  }

  function discard() {
    if (!window.confirm("Discard this recording? The audio, transcript and draft note will be deleted.")) return;
    void act("/discard", { reason: null }, "Recording discarded. Audio, transcript and draft were deleted.").then(() => {
      setRecording(null);
      setNote(null);
    });
  }

  function updateEntry(section: SectionKey, field: string, index: number, change: Partial<NoteEntry>) {
    setNote((current) => {
      if (!current) return current;
      const next = structuredClone(current);
      const list = field === "" ? next.needs_checking : (next[section] as Record<string, NoteEntry[]>)[field];
      list[index] = { ...list[index], ...change };
      return next;
    });
    setDirty(true);
  }

  function addEntry(section: SectionKey, field: string) {
    setNote((current) => {
      if (!current) return current;
      const next = structuredClone(current);
      const entry: NoteEntry = isToothField(field) ? { tooth: "", surfaces: [], text: "", sources: [] } : { text: "", sources: [] };
      (next[section] as Record<string, NoteEntry[]>)[field].push(entry);
      return next;
    });
    setDirty(true);
  }

  function removeEntry(section: SectionKey, field: string, index: number) {
    setNote((current) => {
      if (!current) return current;
      const next = structuredClone(current);
      const list = field === "" ? next.needs_checking : (next[section] as Record<string, NoteEntry[]>)[field];
      list.splice(index, 1);
      return next;
    });
    setDirty(true);
  }

  function focusSources(sources: string[]) {
    setHighlight(sources);
    const first = sources[0];
    if (first) transcriptRef.current?.querySelector(`[data-utterance="${first}"]`)?.scrollIntoView({ block: "nearest", behavior: "smooth" });
  }

  async function copyNote() {
    if (!note) return;
    await navigator.clipboard.writeText(noteAsText(note));
    setCopied(true);
    setTimeout(() => setCopied(false), 2500);
  }

  async function downloadWord() {
    if (!note || !recording) return;
    setDownloading(true);
    try {
      await downloadNoteAsWord(note, {
        recordedAt: recording.createdAt,
        approvedAt: recording.status === "APPROVED" ? recording.approvedAt : null,
        spokenLanguage: recording.language.startsWith("en") ? undefined : languageLabel(recording.language),
      });
    } catch {
      setMessage("The Word document could not be created. Try again, or use Copy as text.");
    } finally {
      setDownloading(false);
    }
  }

  if (canSelectPractice && !practiceId) {
    return <p className="practice-context-message" role="status">Choose a practice to use Den Scribe.</p>;
  }
  if (access === "checking") {
    return <p className="practice-context-message" role="status">Checking access…</p>;
  }
  if (access === "denied") {
    return (
      <main className="mx-auto max-w-3xl">
        <section className="rounded-2xl border border-slate-200 bg-white p-6">
          <p className="text-xs font-semibold uppercase tracking-wide text-rose-700">Den Scribe</p>
          <h1 className="mt-2 text-2xl font-semibold text-emerald-950">Available to dentists</h1>
          <p className="mt-2 text-sm text-slate-600">{message || "Den Scribe is available to dentists working at this practice."}</p>
          <p className="mt-2 text-sm text-slate-600">If you are a dentist here, ask your practice manager to check your job role in Den Staff.</p>
        </section>
      </main>
    );
  }

  const reviewing = recording?.status === "REVIEW";
  const approved = recording?.status === "APPROVED";
  const flags = note?.needs_checking ?? [];
  const transcript = recording?.transcript ?? [];
  const playbackUrl = playback && recording && playback.recordingId === recording.id ? playback.url : "";
  const testMode = providers && (providers.transcription === "fake" || providers.notes === "fake");
  const utteranceById = new Map(transcript.map((utterance) => [utterance.id, utterance]));
  const sourceLabel = (id: string) => {
    const utterance = utteranceById.get(id);
    return utterance ? `${speakerName(utterance)} ${clock(utterance.start)}` : id;
  };

  return (
    <main className="mx-auto max-w-7xl space-y-6">
      <header>
        <p className="text-xs font-semibold uppercase tracking-wide text-rose-700">Den Scribe</p>
        <h1 className="mt-2 text-3xl font-semibold text-emerald-950">Clinical notes from the appointment</h1>
        <p className="mt-2 text-sm text-slate-600">
          Record the appointment, review the draft against the transcript, edit it, then approve. Nothing is final until you approve it.
        </p>
      </header>

      {testMode && (
        <div className="rounded-lg border border-amber-300 bg-amber-50 p-4 text-sm text-amber-950" role="note">
          <p className="font-semibold">Test mode</p>
          <p className="mt-1">
            {providers.transcription === "fake"
              ? "Speech-to-text is not connected: every recording shows the same sample transcript, not your words. "
              : "Speech-to-text is connected: transcripts are your real recordings. "}
            {providers.notes === "fake"
              ? "Notes are a fixed sample, not drafted from the transcript."
              : "Notes are drafted from the transcript."}
          </p>
          <p className="mt-1">Use &ldquo;Check microphone&rdquo; below to confirm your microphone, and listen back to each recording.</p>
        </div>
      )}

      {message && <p className="rounded-lg bg-rose-50 p-3 text-sm text-rose-900" role="status">{message}</p>}

      {!recording && (
        <section className="rounded-2xl border border-slate-200 bg-white p-5">
          <h2 className="text-lg font-semibold">New recording</h2>
          <label className="mt-4 block text-sm font-medium">
            Language spoken in the appointment
            <select
              className="mt-2 block min-h-11 w-full max-w-sm rounded-lg border border-slate-300 bg-white px-3"
              value={language}
              onChange={(event) => {
                setLanguage(event.target.value);
                storeLanguage(event.target.value);
              }}
            >
              {languages.map((option) => (
                <option key={option.code} value={option.code}>{option.label}</option>
              ))}
            </select>
          </label>
          {!language.startsWith("en") && (
            <p className="mt-2 text-sm text-slate-600">
              The transcript will be in {languageLabel(language)}. The note will be drafted in English, and translations to check will be listed under &ldquo;Needs checking&rdquo;.
            </p>
          )}
          <MicrophoneCheck
            microphones={microphones}
            deviceId={microphoneId}
            disabled={busy || capturing}
            onDeviceChange={(deviceId) => {
              setMicrophoneId(deviceId);
              storeMicrophone(deviceId);
            }}
            onPermissionGranted={() => void refreshMicrophones()}
          />
          <label className="mt-4 flex items-start gap-3 text-sm">
            <input className="mt-1 h-4 w-4" type="checkbox" checked={consent} onChange={(event) => setConsent(event.target.checked)} />
            <span>The patient has been told the appointment will be recorded to help write their clinical notes, and has agreed.</span>
          </label>
          <button className={`${primaryButton} mt-4`} type="button" disabled={busy || !consent} onClick={startRecording}>
            {busy ? "Starting…" : "Start recording"}
          </button>
          <p className="mt-3 text-sm text-slate-600">Audio is encrypted while stored and deleted once you approve or discard the note.</p>
        </section>
      )}

      {recording?.status === "AWAITING_AUDIO" && (
        <section className="rounded-2xl border border-rose-200 bg-white p-5" aria-live="polite">
          <p className="flex items-center gap-3 text-lg font-semibold text-rose-800">
            {capturing && <span className="inline-block h-3 w-3 animate-pulse rounded-full bg-rose-600" aria-hidden="true" />}
            {capturing ? "Recording" : "Uploading"} <span className="font-mono">{clock(elapsed)}</span>
          </p>
          {capturing && (
            <div className="mt-3">
              <LevelMeter stream={liveStream} label="Recording level" />
            </div>
          )}
          <button className={`${primaryButton} mt-4`} type="button" disabled={busy || !capturing} onClick={stopRecording}>
            {busy ? "Uploading…" : "Stop and draft note"}
          </button>
        </section>
      )}

      {recording?.status === "PROCESSING" && (
        <section className="rounded-2xl border border-slate-200 bg-white p-5" aria-live="polite">
          <h2 className="text-lg font-semibold">Drafting the note…</h2>
          <p className="mt-2 text-sm text-slate-600">Transcribing and drafting usually takes under a minute. You can leave this page and come back from your recent recordings.</p>
          {playbackUrl && <ListenBack url={playbackUrl} />}
        </section>
      )}

      {recording?.status === "FAILED" && (
        <section className="rounded-2xl border border-amber-300 bg-white p-5">
          <h2 className="text-lg font-semibold">The note could not be drafted</h2>
          <p className="mt-2 text-sm text-slate-700">{recording.failureMessage ?? "Something went wrong."}</p>
          {playbackUrl && <ListenBack url={playbackUrl} />}
          <div className="mt-4 flex flex-wrap gap-2">
            <button className={primaryButton} type="button" disabled={busy} onClick={() => act("/retry", undefined, "Trying again…")}>Try again</button>
            <button className={secondaryButton} type="button" disabled={busy} onClick={discard}>Discard recording</button>
            <button className={secondaryButton} type="button" onClick={() => setRecording(null)}>Close</button>
          </div>
        </section>
      )}

      {(reviewing || approved) && note && (
        <section className="grid gap-6 lg:grid-cols-[minmax(0,2fr)_minmax(0,3fr)]">
          <div className="rounded-2xl border border-slate-200 bg-white p-5 lg:sticky lg:top-4 lg:max-h-[calc(100vh-2rem)] lg:overflow-y-auto">
            <h2 className="text-lg font-semibold">Transcript</h2>
            <p className="mt-1 text-sm text-slate-600">
              {languageLabel(recording.language)}. Speakers are numbered automatically. Select a source on the note to see where it came from.
            </p>
            {playbackUrl && <ListenBack url={playbackUrl} />}
            {recording.transcriptProvider === "fake" && (
              <p className="mt-3 rounded-lg bg-amber-50 p-3 text-sm text-amber-900">
                Sample transcript from test mode. It is not what was said in your recording.
              </p>
            )}
            <ol className="mt-4 space-y-2" ref={transcriptRef}>
              {transcript.map((utterance) => (
                <li
                  key={utterance.id}
                  data-utterance={utterance.id}
                  className={`rounded-lg border p-3 text-sm ${highlight.includes(utterance.id) ? "border-rose-400 bg-rose-50" : "border-slate-200"}`}
                >
                  <p className="text-xs font-semibold text-slate-500">
                    <span className="text-slate-800">{speakerName(utterance)}</span> · {clock(utterance.start)}
                  </p>
                  <p className="mt-1 text-slate-800">{utterance.text}</p>
                </li>
              ))}
            </ol>
          </div>

          <div className="space-y-4">
            <div className="rounded-2xl border border-slate-200 bg-white p-5">
              <div className="flex flex-wrap items-center justify-between gap-3">
                <div>
                  <h2 className="text-lg font-semibold">{approved ? "Approved note" : "Draft note"}</h2>
                  <p className="text-sm text-slate-600">
                    {approved && recording.approvedAt ? `Approved ${when(recording.approvedAt)}` : "Every entry should be checked against the transcript."}
                    {recording.noteProvider === "fake" && " Offline test mode: this note does not reflect the recording."}
                  </p>
                </div>
                <div className="flex flex-wrap gap-2">
                  <button className={primaryButton} type="button" onClick={() => fullNoteRef.current?.showModal()}>View full note</button>
                  <button className={secondaryButton} type="button" onClick={copyNote}>{copied ? "Copied" : "Copy as text"}</button>
                  <button className={secondaryButton} type="button" disabled={downloading} onClick={downloadWord}>
                    {downloading ? "Preparing…" : "Download Word"}
                  </button>
                </div>
              </div>
              {!approved && (
                <p className="mt-3 text-sm text-slate-600">
                  The full note, copy and download include your unsaved edits. Downloads before approval are marked as a draft.
                </p>
              )}
            </div>

            <dialog
              ref={fullNoteRef}
              aria-labelledby="full-note-title"
              className="m-auto w-[min(48rem,calc(100vw-2rem))] max-h-[calc(100vh-2rem)] overflow-y-auto rounded-2xl border border-slate-200 bg-white p-0 text-emerald-950 shadow-xl backdrop:bg-slate-900/40"
            >
              <div className="sticky top-0 flex flex-wrap items-center justify-between gap-3 border-b border-slate-200 bg-white px-6 py-4">
                <div>
                  <h2 id="full-note-title" className="text-lg font-semibold">{approved ? "Approved note" : "Draft note"}</h2>
                  <p className="text-sm text-slate-600">
                    Recorded {when(recording.createdAt)}
                    {approved && recording.approvedAt ? ` · Approved ${when(recording.approvedAt)}` : " · Not yet approved"}
                  </p>
                </div>
                <div className="flex flex-wrap gap-2">
                  <button className={secondaryButton} type="button" onClick={copyNote}>{copied ? "Copied" : "Copy as text"}</button>
                  <button className={secondaryButton} type="button" disabled={downloading} onClick={downloadWord}>
                    {downloading ? "Preparing…" : "Download Word"}
                  </button>
                  <button className={secondaryButton} type="button" onClick={() => fullNoteRef.current?.close()}>Close</button>
                </div>
              </div>
              <FullNote note={note} />
            </dialog>

            {flags.length > 0 && (
              <div className="rounded-2xl border border-amber-300 bg-amber-50 p-5">
                <h3 className="font-semibold text-amber-900">{NEEDS_CHECKING_LABEL}</h3>
                <EntryList
                  entries={flags}
                  tooth={false}
                  readOnly={approved}
                  onFocus={focusSources}
                  sourceLabel={sourceLabel}
                  onChange={(index, change) => updateEntry("subjective", "", index, change)}
                  onRemove={(index) => removeEntry("subjective", "", index)}
                  removeLabel="Resolved"
                />
              </div>
            )}

            {NOTE_SECTIONS.map((section) => (
              <div key={section.key} className="rounded-2xl border border-slate-200 bg-white p-5">
                <h3 className="text-base font-semibold text-emerald-950">{section.label}</h3>
                {section.fields.map((field) => {
                  const entries = (note[section.key] as Record<string, NoteEntry[]>)[field.key] ?? [];
                  if (approved && entries.length === 0) return null;
                  return (
                    <div key={field.key} className="mt-4">
                      <h4 className="text-sm font-semibold text-slate-700">{field.label}</h4>
                      {entries.length === 0 && <p className="mt-1 text-sm text-slate-500">Not stated</p>}
                      <EntryList
                        entries={entries}
                        tooth={isToothField(field.key)}
                        readOnly={approved}
                        onFocus={focusSources}
                        sourceLabel={sourceLabel}
                        onChange={(index, change) => updateEntry(section.key, field.key, index, change)}
                        onRemove={(index) => removeEntry(section.key, field.key, index)}
                        removeLabel="Remove"
                      />
                      {!approved && (
                        <button className="mt-2 text-sm font-semibold text-rose-700 hover:underline" type="button" onClick={() => addEntry(section.key, field.key)}>
                          + Add {field.label.toLowerCase()}
                        </button>
                      )}
                    </div>
                  );
                })}
              </div>
            ))}

            {reviewing && (
              <div className="rounded-2xl border border-slate-200 bg-white p-5">
                {flags.length > 0 && (
                  <label className="flex items-start gap-3 text-sm">
                    <input className="mt-1 h-4 w-4" type="checkbox" checked={checkedFlags} onChange={(event) => setCheckedFlags(event.target.checked)} />
                    <span>I have checked the items marked for checking.</span>
                  </label>
                )}
                <div className="mt-4 flex flex-wrap gap-2">
                  <button
                    className={primaryButton}
                    type="button"
                    disabled={busy || (flags.length > 0 && !checkedFlags)}
                    onClick={() => act("/approve", { note }, "Note approved. The audio has been deleted.")}
                  >
                    Approve note
                  </button>
                  <button className={secondaryButton} type="button" disabled={busy || !dirty} onClick={() => act("/note", { note }, "Changes saved.")}>
                    {dirty ? "Save changes" : "Saved"}
                  </button>
                  <button className={secondaryButton} type="button" disabled={busy} onClick={discard}>Discard</button>
                </div>
              </div>
            )}

            {approved && (
              <button className={primaryButton} type="button" onClick={() => setRecording(null)}>Record another appointment</button>
            )}
          </div>
        </section>
      )}

      <section className="rounded-2xl border border-slate-200 bg-white p-5">
        <h2 className="text-lg font-semibold">Your recent recordings</h2>
        <p className="mt-1 text-sm text-slate-600">Only you can see recordings and notes you made.</p>
        {recent.length === 0 ? (
          <p className="mt-4 text-sm">No recordings yet.</p>
        ) : (
          <ul className="mt-4 divide-y divide-slate-200">
            {recent.map((item) => (
              <li key={item.id}>
                <button
                  className="flex w-full flex-wrap items-center justify-between gap-2 py-3 text-left hover:bg-slate-50 focus-visible:outline-2 focus-visible:outline-rose-700"
                  type="button"
                  onClick={() => open(item.id)}
                  disabled={capturing}
                >
                  <span>
                    <span className="block text-sm font-semibold text-emerald-950">
                      {when(item.createdAt)}
                      {!item.language.startsWith("en") && <span className="font-normal text-slate-600"> · {languageLabel(item.language)}</span>}
                    </span>
                    <span className="block text-sm text-slate-600">{item.preview ?? (item.durationSeconds ? `${clock(item.durationSeconds)} recorded` : "")}</span>
                  </span>
                  <span className="rounded-full bg-slate-100 px-3 py-1 text-xs font-semibold text-slate-700">{statusLabels[item.status]}</span>
                </button>
              </li>
            ))}
          </ul>
        )}
      </section>
    </main>
  );
}

/** Read-only view of the note as it will be copied or downloaded. */
function FullNote({ note }: { note: ScribeNote }) {
  const outline = noteOutline(note);
  const unresolved = note.needs_checking.length;
  return (
    <div className="space-y-6 px-6 py-5">
      {unresolved > 0 && (
        <p className="rounded-lg bg-amber-50 p-3 text-sm text-amber-900">
          {unresolved === 1 ? "1 item" : `${unresolved} items`} under &ldquo;{NEEDS_CHECKING_LABEL}&rdquo; {unresolved === 1 ? "is" : "are"} not included. Resolve or move them into the note first.
        </p>
      )}
      {outline.length === 0 && <p className="text-sm text-slate-600">No clinical content was recorded in this note.</p>}
      {outline.map((section) => (
        <section key={section.title}>
          <h3 className="border-b border-slate-200 pb-1 text-base font-semibold text-emerald-950">{section.title}</h3>
          {section.fields.map((field) => (
            <div key={field.label} className="mt-3">
              <h4 className="text-sm font-semibold text-slate-700">{field.label}</h4>
              <ul className="mt-1 list-disc space-y-1 pl-5 text-sm text-slate-800">
                {field.lines.map((line, index) => (
                  // biome-ignore lint/suspicious/noArrayIndexKey: lines are plain text and may repeat; order is stable while shown.
                  <li key={index}>{line}</li>
                ))}
              </ul>
            </div>
          ))}
        </section>
      ))}
    </div>
  );
}

function ListenBack({ url }: { url: string }) {
  return (
    <div className="mt-3">
      <p className="text-sm font-medium">Listen to this recording</p>
      <p className="text-xs text-slate-600">Played from this browser. It is gone if you reload the page.</p>
      {/* biome-ignore lint/a11y/useMediaCaption: the transcript beside it serves as the text alternative. */}
      <audio className="mt-2 w-full" controls src={url} />
    </div>
  );
}

function EntryList({
  entries,
  tooth,
  readOnly,
  onFocus,
  sourceLabel,
  onChange,
  onRemove,
  removeLabel,
}: {
  entries: NoteEntry[];
  tooth: boolean;
  readOnly: boolean;
  onFocus: (sources: string[]) => void;
  sourceLabel: (id: string) => string;
  onChange: (index: number, change: Partial<NoteEntry>) => void;
  onRemove: (index: number) => void;
  removeLabel: string;
}) {
  return (
    <ul className="mt-2 space-y-2">
      {entries.map((entry, index) => (
        // biome-ignore lint/suspicious/noArrayIndexKey: entries have no identity; order is the identity while editing.
        <li key={index} className="rounded-lg border border-slate-200 p-3">
          {readOnly ? (
            <p className="text-sm text-slate-800">
              {tooth && entry.tooth ? <strong>{entry.tooth}{entry.surfaces?.length ? ` ${entry.surfaces.join("")}` : ""}: </strong> : null}
              {entry.text}
            </p>
          ) : (
            <div className="space-y-2">
              {tooth && (
                <div className="flex flex-wrap items-center gap-3">
                  <label className="text-xs font-semibold text-slate-600">
                    Tooth (FDI)
                    <input
                      className="ml-2 min-h-9 w-16 rounded-lg border border-slate-300 px-2 text-sm"
                      inputMode="numeric"
                      maxLength={2}
                      value={entry.tooth ?? ""}
                      onChange={(event) => onChange(index, { tooth: event.target.value.trim() })}
                    />
                  </label>
                  <fieldset className="flex flex-wrap gap-1">
                    <legend className="sr-only">Surfaces</legend>
                    {SURFACES.map((surface) => {
                      const on = entry.surfaces?.includes(surface.code) ?? false;
                      return (
                        <button
                          key={surface.code}
                          type="button"
                          title={surface.label}
                          aria-pressed={on}
                          className={`min-h-9 min-w-9 rounded-md border text-xs font-semibold ${on ? "border-rose-600 bg-rose-600 text-white" : "border-slate-300 bg-white text-slate-700"}`}
                          onClick={() =>
                            onChange(index, {
                              surfaces: on ? (entry.surfaces ?? []).filter((code) => code !== surface.code) : [...(entry.surfaces ?? []), surface.code],
                            })
                          }
                        >
                          {surface.code}
                        </button>
                      );
                    })}
                  </fieldset>
                </div>
              )}
              <textarea
                className="block w-full rounded-lg border border-slate-300 px-3 py-2 text-sm"
                rows={Math.min(6, Math.max(1, Math.ceil(entry.text.length / 80)))}
                maxLength={2000}
                value={entry.text}
                onChange={(event) => onChange(index, { text: event.target.value })}
              />
            </div>
          )}
          <div className="mt-2 flex flex-wrap items-center gap-2 text-xs">
            {entry.sources.length === 0 ? (
              <span className="rounded-full bg-amber-100 px-2 py-0.5 font-semibold text-amber-900">No transcript source</span>
            ) : (
              entry.sources.map((source) => (
                <button
                  key={source}
                  type="button"
                  className="rounded-full bg-slate-100 px-2 py-0.5 font-semibold text-slate-700 hover:bg-rose-100"
                  onClick={() => onFocus(entry.sources)}
                >
                  {sourceLabel(source)}
                </button>
              ))
            )}
            {!readOnly && (
              <button type="button" className="ml-auto font-semibold text-slate-500 hover:text-rose-700" onClick={() => onRemove(index)}>
                {removeLabel}
              </button>
            )}
          </div>
        </li>
      ))}
    </ul>
  );
}
