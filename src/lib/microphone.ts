"use client";

import { useCallback, useEffect, useState } from "react";

const MICROPHONE_STORAGE_KEY = "denscribe.microphone";

export type Microphone = { deviceId: string; label: string };

/** Audio constraints for the chosen microphone, falling back to the system default. */
export function microphoneConstraints(deviceId: string): MediaStreamConstraints {
  return {
    audio: {
      ...(deviceId ? { deviceId: { exact: deviceId } } : {}),
      echoCancellation: true,
      noiseSuppression: true,
    },
  };
}

export function readStoredMicrophone() {
  try {
    return window.localStorage.getItem(MICROPHONE_STORAGE_KEY) ?? "";
  } catch {
    return "";
  }
}

export function storeMicrophone(deviceId: string) {
  try {
    window.localStorage.setItem(MICROPHONE_STORAGE_KEY, deviceId);
  } catch {
    // Remembering the choice is a convenience only.
  }
}

/**
 * Lists audio inputs. Browsers hide device names until the site has microphone permission,
 * so call refresh() again after getUserMedia succeeds.
 */
export function useMicrophones() {
  const [microphones, setMicrophones] = useState<Microphone[]>([]);

  const refresh = useCallback(async () => {
    if (!navigator.mediaDevices?.enumerateDevices) return;
    const devices = await navigator.mediaDevices.enumerateDevices();
    const inputs = devices.filter((device) => device.kind === "audioinput" && device.deviceId !== "communications");
    setMicrophones(
      inputs.map((device, index) => ({
        deviceId: device.deviceId === "default" ? "" : device.deviceId,
        label: device.label || (device.deviceId === "default" ? "System default microphone" : `Microphone ${index + 1}`),
      })),
    );
  }, []);

  useEffect(() => {
    void refresh();
    navigator.mediaDevices?.addEventListener?.("devicechange", refresh);
    return () => navigator.mediaDevices?.removeEventListener?.("devicechange", refresh);
  }, [refresh]);

  return { microphones, refresh };
}

/** Live input level from 0 to 1 for a stream, updated each animation frame. */
export function useInputLevel(stream: MediaStream | null) {
  const [level, setLevel] = useState(0);

  useEffect(() => {
    if (!stream) {
      setLevel(0);
      return;
    }
    const context = new AudioContext();
    const analyser = context.createAnalyser();
    analyser.fftSize = 1024;
    context.createMediaStreamSource(stream).connect(analyser);
    const samples = new Float32Array(analyser.fftSize);
    let frame = 0;
    const tick = () => {
      analyser.getFloatTimeDomainData(samples);
      let sum = 0;
      for (const sample of samples) sum += sample * sample;
      const rms = Math.sqrt(sum / samples.length);
      // Map roughly -60 dBFS..0 dBFS onto 0..1 so normal speech sits mid-scale.
      const db = 20 * Math.log10(Math.max(rms, 1e-6));
      setLevel(Math.min(1, Math.max(0, (db + 60) / 60)));
      frame = requestAnimationFrame(tick);
    };
    tick();
    return () => {
      cancelAnimationFrame(frame);
      void context.close();
    };
  }, [stream]);

  return level;
}
