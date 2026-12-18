"use client";

import { useState, type FormEvent } from "react";
import { getKeycloak, initializeKeycloak } from "../lib/keycloak";

type Day = {
  dayOfWeek: number;
  working: boolean;
  startTime: string;
  endTime: string;
  lunchStart: string;
  lunchEnd: string;
};
type Period = { dayOfWeek: number; amStart: string; amEnd: string; pmStart: string; pmEnd: string; valid: boolean };
type Schedule = {
  configured: boolean;
  days: { dayOfWeek: number; working: boolean; startTime: string | null; endTime: string | null }[];
  periods: Period[];
};
const dayNames = ["Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday"];
const apiBase = process.env.NEXT_PUBLIC_DENTSTAFF_API_URL ?? "http://localhost:8085";
const time = (value: string | null | undefined) => value?.slice(0, 5) ?? "";

function emptyWeek(): Day[] {
  return dayNames.map((_, index) => ({ dayOfWeek: index + 1, working: false, startTime: "", endTime: "", lunchStart: "", lunchEnd: "" }));
}

function copyOptions(days: Day[], targetDay: number) {
  const seen = new Set<string>();
  return days.filter((day) => {
    if (day.dayOfWeek === targetDay || !day.working || !day.startTime || !day.endTime || day.startTime === day.endTime
      || (!!day.lunchStart !== !!day.lunchEnd)) return false;
    const key = [day.startTime, day.lunchStart, day.lunchEnd, day.endTime].join("-");
    if (seen.has(key)) return false;
    seen.add(key);
    return true;
  });
}

export default function PracticeWeeklySchedule({ practiceId, practiceName }: { practiceId: string; practiceName: string }) {
  const [open, setOpen] = useState(false);
  const [days, setDays] = useState<Day[]>(emptyWeek);
  const [mismatches, setMismatches] = useState<string[]>([]);
  const [configured, setConfigured] = useState(false);
  const [loaded, setLoaded] = useState(false);
  const [busy, setBusy] = useState(false);
  const [message, setMessage] = useState("");

  async function requestSchedule(method: "GET" | "PUT") {
    setBusy(true);
    setMessage("");
    try {
      await initializeKeycloak();
      const keycloak = getKeycloak();
      await keycloak.updateToken(30);
      const scheduleDays = days.map((day) => ({
        dayOfWeek: day.dayOfWeek, working: day.working,
        startTime: day.working ? day.startTime : null, endTime: day.working ? day.endTime : null,
      }));
      const periods = days.filter((day) => day.working && day.lunchStart && day.lunchEnd).map((day) => ({
        dayOfWeek: day.dayOfWeek, amStart: day.startTime, amEnd: day.lunchStart, pmStart: day.lunchEnd, pmEnd: day.endTime,
      }));
      const response = await fetch(`${apiBase}/api/v1/practice-schedules/${practiceId}`, {
        method, cache: "no-store",
        headers: {
          Authorization: `Bearer ${keycloak.token ?? ""}`,
          ...(method === "PUT" ? { "Content-Type": "application/json" } : {}),
        },
        ...(method === "PUT" ? { body: JSON.stringify({ days: scheduleDays, periods }) } : {}),
      });
      const result = await response.json();
      if (!response.ok) throw new Error(result.message ?? "The weekly schedule could not be loaded or saved.");
      const schedule = result as Schedule;
      const next = emptyWeek().map((day) => {
        const saved = schedule.days.find((item) => item.dayOfWeek === day.dayOfWeek);
        const period = schedule.periods.find((item) => item.dayOfWeek === day.dayOfWeek);
        return { ...day, working: saved?.working ?? false, startTime: time(saved?.startTime), endTime: time(saved?.endTime),
          lunchStart: time(period?.amEnd), lunchEnd: time(period?.pmStart) };
      });
      const changed = schedule.periods.filter((period) => {
        const day = schedule.days.find((item) => item.dayOfWeek === period.dayOfWeek);
        return !day?.working || !period.valid || time(period.amStart) !== time(day.startTime) || time(period.pmEnd) !== time(day.endTime);
      }).map((period) => dayNames[period.dayOfWeek - 1]);
      setDays(next);
      setMismatches(changed);
      setConfigured(schedule.configured);
      setLoaded(true);
      if (method === "PUT") setMessage("Working schedule and rota times saved.");
    } catch (error) {
      setMessage(error instanceof Error ? error.message : "The weekly schedule could not be loaded or saved.");
    } finally { setBusy(false); }
  }

  function updateDay(index: number, patch: Partial<Day>) {
    setDays((current) => current.map((day, dayIndex) => dayIndex === index ? { ...day, ...patch } : day));
  }

  function save(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (days.some((day) => day.working && (!!day.lunchStart !== !!day.lunchEnd))) {
      setMessage("Enter both lunch start and lunch end, or leave both blank.");
      return;
    }
    if (mismatches.length && !window.confirm(`Existing AM/PM times for ${mismatches.join(", ")} differ from opening hours or are invalid. Saving will replace them with the times shown here. Continue?`)) return;
    void requestSchedule("PUT");
  }

  if (!open) return <button className="mt-4 text-sm font-semibold text-emerald-700 hover:text-emerald-900"
    onClick={() => { setOpen(true); void requestSchedule("GET"); }} type="button">Configure working days and hours</button>;

  return <div className="mt-4 border-t border-slate-200 pt-4">
    <h4 className="text-sm font-semibold text-emerald-950">Working schedule and rota times for {practiceName}</h4>
    <p className="mt-1 text-xs leading-5 text-slate-600">Select the days the practice is open. AM starts at opening and ends when lunch starts; PM starts when lunch ends and finishes at closing. Leave both lunch fields blank if AM/PM times are not yet configured. An end time earlier than opening means the next day. Existing leave hours are not recalculated.</p>
    {busy && <p className="mt-2 text-sm text-slate-500" role="status">Loading or saving schedule…</p>}
    {message && <p className="mt-2 text-sm text-slate-700" role="status">{message}</p>}
    {loaded ? <form className="mt-3 space-y-3" onSubmit={save}>
      {!configured && <p className="text-sm text-amber-800">No schedule has been configured yet.</p>}
      {mismatches.length > 0 && <p className="text-sm text-amber-800">Existing AM/PM boundaries for {mismatches.join(", ")} differ from opening hours or are invalid. Review the times before saving.</p>}
      {days.map((day, index) => {
        const options = copyOptions(days, day.dayOfWeek);
        return <div className="rounded-lg bg-slate-50 p-3" key={day.dayOfWeek}>
          <label className="flex items-center gap-2 text-sm font-medium text-slate-800">
            <input checked={day.working} disabled={busy} onChange={(event) => updateDay(index, { working: event.target.checked })} type="checkbox" />
            {dayNames[index]} {day.working ? "" : "(closed)"}
          </label>
          {day.working && <div className="mt-2 flex flex-wrap gap-3">
            {([
              ["startTime", "Opening / AM start"],
              ["lunchStart", "Lunch starts / AM end"],
              ["lunchEnd", "Lunch ends / PM start"],
              ["endTime", "Closing / PM end"],
            ] as const).map(([field, label]) => <label className="text-xs font-medium text-slate-700" key={field}>
              {label}
              <input className="mt-1 block rounded-lg border border-slate-300 bg-white px-2 py-2" disabled={busy}
                onChange={(event) => updateDay(index, { [field]: event.target.value })}
                required={field === "startTime" || field === "endTime" || !!day.lunchStart || !!day.lunchEnd}
                type="time" value={day[field]} />
            </label>)}
            {day.startTime && day.endTime && day.endTime < day.startTime && <span className="self-end pb-2 text-xs text-slate-600">Closes next day</span>}
            {options.length > 0 && <label className="text-xs font-medium text-slate-700">
              Copy times for {dayNames[index]}
              <select className="mt-1 block max-w-full rounded-lg border border-slate-300 bg-white px-2 py-2"
                disabled={busy} value="" onChange={(event) => {
                  const source = options.find((item) => item.dayOfWeek === Number(event.target.value));
                  if (source) updateDay(index, { startTime: source.startTime, endTime: source.endTime, lunchStart: source.lunchStart, lunchEnd: source.lunchEnd });
                }}>
                <option value="">Choose times</option>
                {options.map((source) => <option key={source.dayOfWeek} value={source.dayOfWeek}>
                  {source.startTime}–{source.endTime}{source.lunchStart ? ` (lunch ${source.lunchStart}–${source.lunchEnd})` : " (no AM/PM times)"}
                </option>)}
              </select>
            </label>}
          </div>}
        </div>;
      })}
      <button className="rounded-lg bg-emerald-700 px-4 py-2 text-sm font-semibold text-white disabled:opacity-60"
        disabled={busy} type="submit">Save working schedule and rota times</button>
    </form> : !busy && <button className="mt-3 text-sm font-semibold text-emerald-700" onClick={() => void requestSchedule("GET")} type="button">Retry loading schedule</button>}
    <button className="mt-3 block text-sm font-semibold text-slate-600" disabled={busy}
      onClick={() => { setOpen(false); setLoaded(false); setMessage(""); }} type="button">Close</button>
  </div>;
}
