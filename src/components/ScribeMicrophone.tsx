"use client";

import { useEffect, useRef, useState } from "react";
import { type Microphone, microphoneConstraints, useInputLevel } from "../lib/microphone";

const SAMPLE_SECONDS = 8;

export function LevelMeter({ stream, label = "Microphone level" }: { stream: MediaStream | null; label?: string }) {
  const level = useInputLevel(stream);
  const percent = Math.round(level * 100);
  const hint = !stream ? "" : level < 0.35 ? "Quiet: speak up or move the microphone closer" : level > 0.92 ? "Very loud: may distort" : "Good level";
  return (
    <div>
      <meter className="sr-only" aria-label={label} min={0} max={100} value={percent} />
      <div className="h-3 w-full max-w-sm overflow-hidden rounded-full bg-slate-200" aria-hidden="true">
        <div
          className={`h-full rounded-full transition-[width] duration-75 ${level > 0.92 ? "bg-amber-500" : "bg-emerald-500"}`}
          style={{ width: `${percent}%` }}
        />
      </div>
      {hint && <p className="mt-1 text-xs text-slate-600">{hint}</p>}
    </div>
  );
}

/**
 * Microphone picker with a live level meter and a short test recording that is played back
 * in the browser only. Nothing from the check is uploaded.
 */
export function MicrophoneCheck({
  label = "Microphone",
  microphones,
  deviceId,
  onDeviceChange,
  onPermissionGranted,
  disabled,
}: {
  label?: string;
  microphones: Microphone[];
  deviceId: string;
  onDeviceChange: (deviceId: string) => void;
  onPermissionGranted: () => void;
  disabled: boolean;
}) {
  const [stream, setStream] = useState<MediaStream | null>(null);
  const [sampleUrl, setSampleUrl] = useState("");
  const [sampling, setSampling] = useState(0);
  const [error, setError] = useState("");
  const recorderRef = useRef<MediaRecorder | null>(null);

  useEffect(
    () => () => {
      for (const track of stream?.getTracks() ?? []) track.stop();
    },
    [stream],
  );

  useEffect(
    () => () => {
      if (sampleUrl) URL.revokeObjectURL(sampleUrl);
    },
    [sampleUrl],
  );

  // A different microphone needs a fresh check.
  // biome-ignore lint/correctness/useExhaustiveDependencies: reset only when the chosen device changes.
  useEffect(() => {
    stop();
  }, [deviceId]);

  // Release the check's microphone when a real recording starts.
  // biome-ignore lint/correctness/useExhaustiveDependencies: stop only reads refs and setters.
  useEffect(() => {
    if (disabled) stop();
  }, [disabled]);

  function stop() {
    recorderRef.current?.stop();
    recorderRef.current = null;
    setStream((current) => {
      for (const track of current?.getTracks() ?? []) track.stop();
      return null;
    });
    setSampling(0);
  }

  async function start() {
    setError("");
    try {
      const next = await navigator.mediaDevices.getUserMedia(microphoneConstraints(deviceId));
      setStream(next);
      onPermissionGranted();
    } catch (cause) {
      setError(
        cause instanceof DOMException && cause.name === "NotAllowedError"
          ? "Microphone access was blocked. Allow the microphone for this site and try again."
          : cause instanceof DOMException && cause.name === "OverconstrainedError"
            ? "That microphone is no longer connected. Choose another."
            : "The microphone could not be opened.",
      );
    }
  }

  function recordSample() {
    if (!stream) return;
    const chunks: Blob[] = [];
    const recorder = new MediaRecorder(stream);
    recorder.ondataavailable = (event) => {
      if (event.data.size > 0) chunks.push(event.data);
    };
    recorder.onstop = () => {
      setSampleUrl(URL.createObjectURL(new Blob(chunks, { type: recorder.mimeType || "audio/webm" })));
      setSampling(0);
    };
    recorder.start();
    recorderRef.current = recorder;
    setSampleUrl("");
    let remaining = SAMPLE_SECONDS;
    setSampling(remaining);
    const timer = setInterval(() => {
      remaining -= 1;
      if (remaining <= 0 || recorderRef.current !== recorder) {
        clearInterval(timer);
        if (recorder.state === "recording") recorder.stop();
        return;
      }
      setSampling(remaining);
    }, 1000);
  }

  return (
    <div className="mt-4 rounded-xl border border-slate-200 p-4">
      <label className="block text-sm font-medium">
        {label}
        <select
          className="mt-2 block min-h-11 w-full max-w-sm rounded-lg border border-slate-300 bg-white px-3"
          value={deviceId}
          disabled={disabled}
          onChange={(event) => onDeviceChange(event.target.value)}
        >
          {microphones.length === 0 && <option value="">System default microphone</option>}
          {microphones.map((microphone) => (
            <option key={microphone.deviceId || "default"} value={microphone.deviceId}>
              {microphone.label}
            </option>
          ))}
        </select>
      </label>
      {microphones.length > 0 && microphones.every((microphone) => microphone.label.startsWith("Microphone ")) && (
        <p className="mt-1 text-xs text-slate-600">Microphone names appear after you allow microphone access with &ldquo;Check microphone&rdquo;.</p>
      )}

      {!stream ? (
        <button
          type="button"
          className="mt-3 min-h-11 rounded-lg border border-slate-300 bg-white px-4 py-2 text-sm font-semibold text-slate-700 hover:bg-slate-50 disabled:opacity-60"
          disabled={disabled}
          onClick={start}
        >
          Check microphone
        </button>
      ) : (
        <div className="mt-3 space-y-3">
          <LevelMeter stream={stream} label={`${label} level`} />
          <div className="flex flex-wrap gap-2">
            <button
              type="button"
              className="min-h-11 rounded-lg border border-slate-300 bg-white px-4 py-2 text-sm font-semibold text-slate-700 hover:bg-slate-50 disabled:opacity-60"
              disabled={sampling > 0}
              onClick={recordSample}
            >
              {sampling > 0 ? `Recording test… ${sampling}s` : `Record ${SAMPLE_SECONDS}-second test`}
            </button>
            <button
              type="button"
              className="min-h-11 rounded-lg border border-slate-300 bg-white px-4 py-2 text-sm font-semibold text-slate-700 hover:bg-slate-50"
              onClick={stop}
            >
              Finish check
            </button>
          </div>
        </div>
      )}
      {sampleUrl && (
        <div className="mt-3">
          <p className="text-sm font-medium">Play back the test (kept in this browser only, not uploaded)</p>
          {/* biome-ignore lint/a11y/useMediaCaption: a microphone test of the user's own voice has no captions. */}
          <audio className="mt-2 w-full max-w-sm" controls src={sampleUrl} />
        </div>
      )}
      {error && <p className="mt-2 text-sm text-rose-800">{error}</p>}
    </div>
  );
}
