"use client";

import { useCallback, useEffect, useState, type FormEvent } from "react";
import { usePracticeContext } from "../../../components/PracticeContext";
import { getKeycloak, hasAnyRealmRole, initializeKeycloak } from "../../../lib/keycloak";

const apiBase = process.env.NEXT_PUBLIC_DENTSTAFF_API_URL ?? "http://localhost:8085";

type Entry = {
  id: string;
  employeeName: string;
  workedDate: string;
  hours: number;
  compensation: "PAY" | "TOIL";
  notes: string | null;
  status: "PENDING" | "APPROVED" | "REJECTED";
  canReview: boolean;
};

export default function OvertimePage() {
  const { selectedPracticeId, canSelectPractice } = usePracticeContext();
  const [entries, setEntries] = useState<Entry[]>([]);
  const [manager, setManager] = useState(false);
  const [date, setDate] = useState("");
  const [hours, setHours] = useState("");
  const [compensation, setCompensation] = useState<"PAY" | "TOIL">("PAY");
  const [notes, setNotes] = useState("");
  const [message, setMessage] = useState("");
  const [loading, setLoading] = useState(true);
  const [saving, setSaving] = useState(false);

  const fetchApi = useCallback(async (path: string, init?: RequestInit) => {
    await initializeKeycloak();
    const keycloak = getKeycloak();
    await keycloak.updateToken(30);
    const response = await fetch(`${apiBase}/api/v1/overtime${path}`, {
      ...init,
      headers: { Authorization: `Bearer ${keycloak.token}`, "Content-Type": "application/json" },
    });
    const result = await response.json();
    if (!response.ok) throw new Error(result.message ?? "Overtime could not be processed.");
    return result;
  }, []);

  const load = useCallback(async () => {
    if (canSelectPractice && !selectedPracticeId) return;
    setLoading(true);
    try {
      const data: Entry[] = await fetchApi(`?practiceId=${encodeURIComponent(selectedPracticeId)}`);
      setEntries(data);
      setManager(hasAnyRealmRole("EMPLOYER", "PRACTICE_MANAGER"));
    } catch (error) {
      setMessage(error instanceof Error ? error.message : "Overtime could not be loaded.");
    } finally {
      setLoading(false);
    }
  }, [canSelectPractice, selectedPracticeId, fetchApi]);

  useEffect(() => { void load(); }, [load]);

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setSaving(true);
    setMessage("");
    try {
      await fetchApi("", { method: "POST", body: JSON.stringify({ workedDate: date, hours: Number(hours), compensation, notes }) });
      setDate("");
      setHours("");
      setNotes("");
      setMessage("Overtime submitted for review.");
      await load();
    } catch (error) {
      setMessage(error instanceof Error ? error.message : "Overtime could not be submitted.");
    } finally {
      setSaving(false);
    }
  }

  async function decide(id: string, status: "APPROVED" | "REJECTED") {
    setSaving(true);
    setMessage("");
    try {
      await fetchApi(`/${id}/decision`, { method: "PUT", body: JSON.stringify({ status }) });
      setMessage(`Overtime ${status.toLowerCase()}.`);
      await load();
    } catch (error) {
      setMessage(error instanceof Error ? error.message : "Overtime could not be reviewed.");
    } finally {
      setSaving(false);
    }
  }

  return (
    <main className="mx-auto max-w-5xl space-y-6">
      <header>
        <p className="text-xs font-semibold uppercase tracking-wide text-emerald-700">Den Staff</p>
        <h1 className="mt-2 text-3xl font-semibold text-emerald-950">Overtime</h1>
        <p className="mt-2 text-sm text-slate-600">Record hours already worked for pay or time in lieu. Entries require review.</p>
        <p className="mt-2 text-sm text-amber-800">Automatic approval after five working days is not yet available. An authorised reviewer must approve each entry.</p>
      </header>
      {message && <p className="rounded-lg bg-emerald-50 p-3 text-sm text-emerald-900" role="status">{message}</p>}
      <form className="grid gap-4 rounded-2xl border border-slate-200 bg-white p-5 sm:grid-cols-2" onSubmit={submit}>
        <h2 className="text-lg font-semibold sm:col-span-2">Record overtime</h2>
        <p className="text-sm text-slate-600 sm:col-span-2">Your entry is recorded against your assigned practice, even if a different practice is selected.</p>
        <label className="text-sm font-medium">Date worked
          <input className="mt-2 block min-h-11 w-full rounded-lg border border-slate-300 px-3" type="date" required value={date} onChange={(event) => setDate(event.target.value)} />
        </label>
        <label className="text-sm font-medium">Hours worked
          <input className="mt-2 block min-h-11 w-full rounded-lg border border-slate-300 px-3" type="number" min="0.01" max="24" step="0.01" required value={hours} onChange={(event) => setHours(event.target.value)} />
        </label>
        <label className="text-sm font-medium">Use overtime for
          <select className="mt-2 block min-h-11 w-full rounded-lg border border-slate-300 bg-white px-3" value={compensation} onChange={(event) => setCompensation(event.target.value === "TOIL" ? "TOIL" : "PAY")}>
            <option value="PAY">Pay</option><option value="TOIL">Time in lieu</option>
          </select>
        </label>
        <label className="text-sm font-medium">Notes (optional)
          <input className="mt-2 block min-h-11 w-full rounded-lg border border-slate-300 px-3" maxLength={1000} value={notes} onChange={(event) => setNotes(event.target.value)} />
        </label>
        <div className="sm:col-span-2"><button className="min-h-11 rounded-lg bg-emerald-700 px-4 py-2 text-sm font-semibold text-white hover:bg-emerald-800 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-emerald-700 disabled:cursor-not-allowed disabled:opacity-60" disabled={saving} type="submit">{saving ? "Saving…" : "Submit overtime"}</button></div>
      </form>
      <section className="rounded-2xl border border-slate-200 bg-white p-5">
        <h2 className="text-lg font-semibold">{manager ? "Practice overtime" : "Your overtime"}</h2>
        <p className="mt-2 text-sm text-slate-600">Approved pay hours are recorded for payroll; no pay amount is calculated.</p>
        {loading ? <p className="mt-4">Loading overtime…</p> : entries.length === 0 ? <p className="mt-4">No overtime recorded yet.</p> : (
          <div className="mt-4 space-y-3">
            {entries.map((entry) => (
              <article className="rounded-xl border border-slate-200 p-4" key={entry.id}>
                <p className="font-semibold">{entry.employeeName} · {entry.workedDate}</p>
                <p className="mt-1 text-sm">{entry.hours} hours · {entry.compensation === "PAY" ? "Pay" : "Time in lieu"} · {entry.status.toLowerCase()}</p>
                {entry.notes && <p className="mt-1 text-sm text-slate-600">{entry.notes}</p>}
                {manager && entry.status === "PENDING" && entry.canReview && (
                  <div className="mt-3 flex gap-2">
                    <button className="min-h-11 rounded-lg bg-emerald-700 px-4 py-2 text-sm font-semibold text-white hover:bg-emerald-800 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-emerald-700 disabled:cursor-not-allowed disabled:opacity-60" disabled={saving} type="button" onClick={() => decide(entry.id, "APPROVED")}>Approve</button>
                    <button className="min-h-11 rounded-lg border border-slate-300 bg-white px-4 py-2 text-sm font-semibold text-slate-700 hover:bg-slate-50 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-emerald-700 disabled:cursor-not-allowed disabled:opacity-60" disabled={saving} type="button" onClick={() => decide(entry.id, "REJECTED")}>Reject</button>
                  </div>
                )}
              </article>
            ))}
          </div>
        )}
      </section>
    </main>
  );
}
