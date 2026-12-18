"use client";

import { useCallback, useEffect, useState } from "react";
import { usePracticeContext } from "../../../components/PracticeContext";
import { getKeycloak, initializeKeycloak } from "../../../lib/keycloak";
import type { RotaAbsence, RotaColleague } from "../../../lib/rota-suggestions";

type Period = "FULL_DAY" | "AM" | "PM";
type Assignment = { colleagueId: string; location: "SURGERY" | "RECEPTION" | "ADMIN"; dentistId: string | null; period?: Period | null };
type PeriodTimes = { dayOfWeek: number; amStart: string; amEnd: string; pmStart: string; pmEnd: string; valid: boolean };
type Day = { date: string; dentistIds: string[]; receptionRequired: number; assignments: Assignment[]; periodTimes?: PeriodTimes | null };
type Plan = { days: Day[] };
type Schedule = { dayOfWeek: number; working: boolean; startTime: string | null; endTime: string | null };
type RotaData = {
  practiceId: string; practiceName: string; canManage: boolean; revision: number;
  draft: Plan | null; published: Plan | null; publishedAt: string | null;
  colleagues: RotaColleague[]; schedule: Schedule[]; absences: RotaAbsence[]; publishedConflicts: string[];
  periods: PeriodTimes[];
};
const api = process.env.NEXT_PUBLIC_DENTSTAFF_API_URL ?? "http://localhost:8085";
const field = "rounded-lg border border-slate-300 bg-white px-3 py-2 text-sm";
const button = "rounded-lg bg-emerald-700 px-4 py-2 text-sm font-semibold text-white hover:bg-emerald-800 disabled:opacity-50";

function monday(date: Date) {
  const utc = new Date(Date.UTC(date.getFullYear(), date.getMonth(), date.getDate()));
  utc.setUTCDate(utc.getUTCDate() - ((utc.getUTCDay() + 6) % 7));
  return utc.toISOString().slice(0, 10);
}
function offset(day: string, count: number) {
  const date = new Date(`${day}T00:00:00Z`);
  date.setUTCDate(date.getUTCDate() + count);
  return date.toISOString().slice(0, 10);
}
function label(date: string) {
  return new Intl.DateTimeFormat("en-GB", { weekday: "long", day: "numeric", month: "short", timeZone: "UTC" })
    .format(new Date(`${date}T00:00:00Z`));
}

export default function RotaPage() {
  const { selectedPracticeId } = usePracticeContext();
  const [week, setWeek] = useState(() => monday(new Date()));
  const [data, setData] = useState<RotaData | null>(null);
  const [plan, setPlan] = useState<Plan | null>(null);
  const [message, setMessage] = useState("");
  const [loading, setLoading] = useState(true);
  const [saving, setSaving] = useState(false);
  const [dirty, setDirty] = useState(false);
  const [forms, setForms] = useState<Record<string, { colleagueId: string; location: Assignment["location"]; dentistId: string; period: Period }>>({});

  const load = useCallback(async () => {
    setLoading(true);
    setMessage("");
    try {
      await initializeKeycloak();
      const keycloak = getKeycloak();
      await keycloak.updateToken(30);
      const query = selectedPracticeId ? `?practiceId=${encodeURIComponent(selectedPracticeId)}` : "";
      const response = await fetch(`${api}/api/v1/rotas/${week}${query}`, { headers: { Authorization: `Bearer ${keycloak.token ?? ""}` } });
      const result = await response.json();
      if (!response.ok) throw new Error(result.message ?? "The rota could not be loaded.");
      const loaded = result as RotaData;
      setData(loaded);
      setPlan(loaded.canManage ? loaded.draft ?? loaded.published : loaded.published);
      setDirty(false);
      setForms({});
    } catch (error) {
      setData(null);
      setPlan(null);
      setMessage(error instanceof Error ? error.message : "The rota could not be loaded.");
    } finally { setLoading(false); }
  }, [week, selectedPracticeId]);

  useEffect(() => { void load(); }, [load]);
  function changeWeek(next: string) {
    if (dirty && !window.confirm("Discard unsaved rota changes?")) return;
    setWeek(next);
  }
  function updateDay(date: string, update: (day: Day) => Day) {
    setPlan((current) => current && { days: current.days.map((day) => day.date === date ? update(day) : day) });
    setDirty(true);
    setMessage("");
  }
  async function generate() {
    if (!data) return;
    if (plan && !window.confirm("Replace the current draft with new suggestions?")) return;
    setSaving(true);
    try {
      const keycloak = getKeycloak();
      await keycloak.updateToken(30);
      const response = await fetch(`${api}/api/v1/rotas/${week}/suggestions?practiceId=${encodeURIComponent(data.practiceId)}`, {
        method: "POST",
        headers: { Authorization: `Bearer ${keycloak.token ?? ""}`, "Content-Type": "application/json" },
        body: JSON.stringify({}),
      });
      const result = await response.json();
      if (!response.ok) throw new Error(result.message ?? "Suggestions could not be created.");
      const suggestions: { plan: Plan; warnings: string[] } = result;
      setPlan(suggestions.plan);
      setDirty(true);
      setMessage(suggestions.warnings.length
        ? `Suggestions created with warnings: ${suggestions.warnings.join(" ")}`
        : "Suggestions created. Check dentists, reception coverage and assignments before saving.");
    } catch (error) { setMessage(error instanceof Error ? error.message : "Suggestions could not be created."); }
    finally { setSaving(false); }
  }
  async function save(publish: boolean) {
    if (!data || !plan) return;
    if (publish && !window.confirm("Publish this rota to all colleagues at this practice?")) return;
    setSaving(true); setMessage("");
    try {
      const keycloak = getKeycloak();
      await keycloak.updateToken(30);
      const response = await fetch(`${api}/api/v1/rotas/${week}?practiceId=${encodeURIComponent(data.practiceId)}`, {
        method: "PUT", headers: { Authorization: `Bearer ${keycloak.token ?? ""}`, "Content-Type": "application/json" },
        body: JSON.stringify({ revision: data.revision, plan, publish }),
      });
      const result = await response.json();
      if (!response.ok) throw new Error([result.message, ...(result.conflicts ?? [])].join(" "));
      await load();
      setMessage(publish ? "Rota published." : `Draft saved.${result.conflicts?.length ? ` Attention: ${result.conflicts.join(" ")}` : ""}`);
    } catch (error) { setMessage(error instanceof Error ? error.message : "The rota could not be saved."); }
    finally { setSaving(false); }
  }
  function addAssignment(day: Day) {
    const form = forms[day.date];
    if (!form?.colleagueId || (form.location === "SURGERY" && !form.dentistId)) {
      setMessage("Choose a colleague and, for surgery, a dentist."); return;
    }
    if (day.assignments.some((assignment) => assignment.colleagueId === form.colleagueId
      && (!assignment.period || assignment.period === "FULL_DAY" || form.period === "FULL_DAY" || assignment.period === form.period))) {
      setMessage("This colleague already has an overlapping assignment."); return;
    }
    updateDay(day.date, (current) => ({ ...current, assignments: [...current.assignments, {
      colleagueId: form.colleagueId, location: form.location, dentistId: form.location === "SURGERY" ? form.dentistId : null, period: form.period,
    }] }));
    setForms((current) => ({ ...current, [day.date]: { ...form, colleagueId: "" } }));
  }
  const personName = (id: string) => data?.colleagues.find((person) => person.id === id)?.name ?? "Former colleague";
  return (
    <section className="space-y-5">
      <div><h1 className="text-2xl font-semibold">Den Rota</h1>
        <p className="mt-1 text-sm text-slate-600">Suggestions assign full days. Managers can assign AM and PM separately; coverage is checked for each period.</p></div>
      <div className="flex flex-wrap items-end gap-3">
        <button className={button} type="button" onClick={() => changeWeek(offset(week, -7))}>Previous week</button>
        <label className="text-sm">Week starting Monday <input className={`${field} ml-2`} type="date" value={week}
          onChange={(event) => { if (event.target.value && new Date(`${event.target.value}T00:00:00Z`).getUTCDay() === 1) changeWeek(event.target.value); else setMessage("Choose a Monday."); }} /></label>
        <button className={button} type="button" onClick={() => changeWeek(offset(week, 7))}>Next week</button>
      </div>
      {message && <p className="rounded-lg bg-amber-50 p-3 text-sm text-amber-900" role="status">{message}</p>}
      {loading ? <p role="status">Loading rota…</p> : data && <>
        <div className="rounded-xl border border-slate-200 bg-white p-4">
          <h2 className="font-semibold">{data.practiceName} · week of {label(week)}</h2>
          <p className="mt-1 text-sm text-slate-600">{data.canManage ? `Editing draft${dirty ? " (unsaved changes)" : ""}. ` : ""}
            {data.publishedAt ? `Published ${new Date(data.publishedAt).toLocaleString("en-GB")}.` : "No published rota."}</p>
          {data.publishedConflicts.length > 0 && <div className="mt-3 rounded-lg bg-rose-50 p-3 text-sm text-rose-800" role="alert">
            Published rota needs review: {data.publishedConflicts.join(" ")}</div>}
          {data.canManage && <div className="mt-4 flex flex-wrap gap-2">
            <button type="button" className={button} disabled={saving} onClick={() => void generate()}>Generate suggestions</button>
            <button type="button" className={button} disabled={!plan || saving} onClick={() => void save(false)}>Save draft</button>
            <button type="button" className={button} disabled={!plan || saving} onClick={() => void save(true)}>Publish rota</button>
          </div>}
        </div>
        {plan ? plan.days.map((day) => {
          const form = forms[day.date] ?? { colleagueId: "", location: "RECEPTION" as const, dentistId: "", period: "FULL_DAY" as const };
          const eligible = data.colleagues.filter((person) => form.location === "RECEPTION"
            ? ["DENTAL_RECEPTIONIST", "DENTAL_NURSE", "HEAD_NURSE"].includes(person.role)
            : form.location === "ADMIN" ? person.role === "HEAD_NURSE"
              : ["DENTAL_NURSE", "TRAINEE_DENTAL_NURSE", "HEAD_NURSE"].includes(person.role));
          const selectedSchedule = data.schedule.find((item) => item.dayOfWeek === (new Date(`${day.date}T00:00:00Z`).getUTCDay() || 7));
          const times = day.periodTimes ?? data.periods.find((item) => item.dayOfWeek === selectedSchedule?.dayOfWeek);
          return <div key={day.date} className="rounded-xl border border-slate-200 bg-white p-4 space-y-3">
            <h3 className="font-semibold">{label(day.date)} {selectedSchedule?.startTime && <span className="text-sm font-normal text-slate-600">· {selectedSchedule.startTime.slice(0, 5)}–{selectedSchedule.endTime?.slice(0, 5)}</span>}</h3>
            <p className="text-sm text-slate-600">{times?.valid ? `AM ${times.amStart.slice(0, 5)}–${times.amEnd.slice(0, 5)} · PM ${times.pmStart.slice(0, 5)}–${times.pmEnd.slice(0, 5)}` : "AM and PM times have not been configured for this day."}</p>
            {data.canManage && <>
              <label className="block text-sm">Reception colleagues needed <input type="number" min="0" max="100" className={`${field} ml-2 w-24`}
                value={day.receptionRequired} onChange={(event) => updateDay(day.date, (current) => ({ ...current, receptionRequired: Number(event.target.value) }))} /></label>
              <fieldset><legend className="text-sm font-semibold">Dentists working</legend><div className="flex flex-wrap gap-3">
                {data.colleagues.filter((person) => person.role === "DENTIST").map((dentist) => <label key={dentist.id} className="text-sm">
                  <input type="checkbox" checked={day.dentistIds.includes(dentist.id)} onChange={(event) => updateDay(day.date, (current) => ({
                    ...current, dentistIds: event.target.checked ? [...current.dentistIds, dentist.id] : current.dentistIds.filter((id) => id !== dentist.id),
                    assignments: event.target.checked ? current.assignments : current.assignments.filter((a) => a.dentistId !== dentist.id),
                  }))} /> {dentist.name}</label>)}</div></fieldset>
            </>}
            <ul className="space-y-1 text-sm">
              {day.assignments.length === 0 && <li>No assignments.</li>}
              {day.assignments.map((assignment, index) => <li key={`${assignment.colleagueId}-${assignment.period ?? "FULL_DAY"}`} className="flex flex-wrap items-center gap-2">
                <span>{assignment.period === "AM" || assignment.period === "PM" ? assignment.period : "Full day"} · {personName(assignment.colleagueId)} — {assignment.location === "SURGERY" ? `Surgery with ${personName(assignment.dentistId ?? "")}` : assignment.location === "ADMIN" ? "Admin" : "Reception"}</span>
                {data.canManage && <button className="text-rose-700 underline" type="button" onClick={() => updateDay(day.date, (current) => ({
                  ...current, assignments: current.assignments.filter((_, itemIndex) => itemIndex !== index),
                }))}>Remove</button>}</li>)}
            </ul>
            {data.canManage && <div className="flex flex-wrap gap-2 items-center">
              <select aria-label={`Assignment type for ${day.date}`} className={field} value={form.location} onChange={(event) => setForms((current) => ({
                ...current, [day.date]: { ...form, colleagueId: "", location: event.target.value as Assignment["location"], dentistId: "" },
              }))}><option value="RECEPTION">Reception</option><option value="SURGERY">Surgery</option><option value="ADMIN">Head nurse admin</option></select>
              <select aria-label={`Colleague for ${day.date}`} className={field} value={form.colleagueId} onChange={(event) => setForms((current) => ({
                ...current, [day.date]: { ...form, colleagueId: event.target.value },
              }))}><option value="">Select colleague</option>{eligible.map((person) => <option key={person.id} value={person.id}>{person.name} ({person.role.replaceAll("_", " ").toLowerCase()})</option>)}</select>
              {form.location === "SURGERY" && <select aria-label={`Dentist for ${day.date}`} className={field} value={form.dentistId} onChange={(event) => setForms((current) => ({
                ...current, [day.date]: { ...form, dentistId: event.target.value },
              }))}><option value="">Select dentist</option>{day.dentistIds.map((id) => <option key={id} value={id}>{personName(id)}</option>)}</select>}
              <select aria-label={`Period for ${day.date}`} className={field} value={form.period} onChange={(event) => setForms((current) => ({
                ...current, [day.date]: { ...form, period: event.target.value as Period },
              }))}><option value="FULL_DAY">Full day</option><option value="AM">AM</option><option value="PM">PM</option></select>
              <button type="button" className={button} onClick={() => addAssignment(day)}>Add assignment</button>
            </div>}
          </div>;
        }) : <p className="text-sm text-slate-600">{data.canManage ? "Generate suggestions to start a draft." : "No rota has been published for this week."}</p>}
      </>}
    </section>
  );
}
