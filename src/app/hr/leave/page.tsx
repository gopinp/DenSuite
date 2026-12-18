"use client";

import { useEffect, useMemo, useState, type FormEvent } from "react";
import { getKeycloak, hasAnyRealmRole, initializeKeycloak } from "../../../lib/keycloak";
import { usePracticeContext } from "../../../components/PracticeContext";

const apiBase = process.env.NEXT_PUBLIC_DENTSTAFF_API_URL ?? "http://localhost:8085";

type LeaveType = "ANNUAL" | "TOIL";
type LeaveStatus = "PENDING" | "PENDING_REVIEW" | "APPROVED" | "REJECTED";
type DayPeriod = "FULL_DAY" | "AM" | "PM";

type LeaveEvent = {
  id: string;
  name: string;
  start: string;
  end: string;
  kind: "annual" | "toil" | "pending" | "pending_review" | "rejected";
  status: LeaveStatus;
  dayPeriod: DayPeriod;
};

type LeaveRequestResponse = {
  id: string;
  employeeId: string;
  employeeName: string;
  employeeEmail: string;
  startDate: string;
  endDate: string;
  leaveType: LeaveType;
  requestHours: number;
  overtimeHours: number;
  comment: string | null;
  status: LeaveStatus;
  managerNote: string | null;
  requestedAt: string | null;
  reviewedByName: string | null;
  reviewedAt: string | null;
  dayPeriod: DayPeriod;
};

type EntitlementResponse = {
  employeeId: string;
  employeeName: string;
  annualLeaveDays: number;
  annualLeaveHours: number;
  overtimeHours: number;
  approvedOvertimeHours: number;
};

type PersonalSummary = {
  annualLeaveDays: number;
  annualLeaveHours: number;
  annualTakenHours: number;
  annualBookedHours: number;
  annualCrossesYear: boolean;
  overtimeHours: number;
  toilBookedHours: number;
  annualRemainingHours: number | null;
  overtimeRemainingHours: number;
};

type ColleagueBalance = {
  employeeId: string;
  annualRemainingHours: number | null;
  annualBookedHours: number;
  annualCrossesYear: boolean;
  toilBookedHours: number;
  overtimeHours: number;
  overtimeRemainingHours: number;
};
const shortWeekdays = ["Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"];

function dateKey(date: Date) {
  const year = date.getFullYear();
  const month = String(date.getMonth() + 1).padStart(2, "0");
  const day = String(date.getDate()).padStart(2, "0");
  return `${year}-${month}-${day}`;
}

function monthStart(date: Date) {
  return new Date(date.getFullYear(), date.getMonth(), 1);
}

function formatMonth(date: Date) {
  return new Intl.DateTimeFormat("en-GB", { month: "long", year: "numeric" }).format(date);
}

export default function LeavePage() {
  const { selectedPracticeId, canSelectPractice } = usePracticeContext();
  const [visibleMonth, setVisibleMonth] = useState(() => monthStart(new Date()));
  const [leave, setLeave] = useState<LeaveEvent[]>([]);
  const [requestOpen, setRequestOpen] = useState(false);
  const [requestStart, setRequestStart] = useState("");
  const [requestEnd, setRequestEnd] = useState("");
  const [requestType, setRequestType] = useState<LeaveType>("ANNUAL");
  const [requestPeriod, setRequestPeriod] = useState<DayPeriod>("FULL_DAY");
  const [requestHours, setRequestHours] = useState("8");
  const [requestNote, setRequestNote] = useState("");
  const [requestMessage, setRequestMessage] = useState("");
  const [showAll, setShowAll] = useState(false);
  const [canManage, setCanManage] = useState(false);
  const [teamEntitlements, setTeamEntitlements] = useState<EntitlementResponse[]>([]);
  const [balances, setBalances] = useState<ColleagueBalance[]>([]);
  const [selectedEmployeeId, setSelectedEmployeeId] = useState("");
  const [loadedPracticeId, setLoadedPracticeId] = useState("");
  const [pendingReview, setPendingReview] = useState<LeaveRequestResponse[]>([]);
  const [personalSummary, setPersonalSummary] = useState<PersonalSummary | null>(null);
  const [personalError, setPersonalError] = useState("");
  const [refreshKey, setRefreshKey] = useState(0);

  useEffect(() => {
    if (canSelectPractice && !selectedPracticeId) return;
    let active = true;
    async function loadLeaveData() {
      try {
        await initializeKeycloak();
        const keycloak = getKeycloak();
        await keycloak.updateToken(30);
        const token = keycloak.token ?? "";
        const headers = { Authorization: `Bearer ${token}` };
        const cacheBuster = refreshKey;
        const manager = hasAnyRealmRole("EMPLOYER", "PRACTICE_MANAGER");
        const [requestsResponse, entitlementsResponse, personalResponse, balancesResponse] = await Promise.all([
          fetch(
            `${apiBase}/api/v1/leave?practiceId=${encodeURIComponent(selectedPracticeId)}&refreshKey=${cacheBuster}`,
            { headers },
          ),
          fetch(
            `${apiBase}/api/v1/leave/entitlements?practiceId=${encodeURIComponent(selectedPracticeId)}&refreshKey=${cacheBuster}`,
            { headers },
          ),
          fetch(`${apiBase}/api/v1/leave/me?refreshKey=${cacheBuster}`, { headers }),
          manager ? fetch(`${apiBase}/api/v1/leave/balances?practiceId=${encodeURIComponent(selectedPracticeId)}`, { headers }) : Promise.resolve(null),
        ]);
        if (personalResponse.ok) {
          const summary = (await personalResponse.json()) as PersonalSummary;
          if (active) {
            setPersonalSummary(summary);
            setPersonalError("");
          }
        } else {
          const result = await personalResponse.json();
          if (active) {
            setPersonalSummary(null);
            setPersonalError(result.message ?? "Your leave summary could not be loaded.");
          }
        }
        if (!requestsResponse.ok || !entitlementsResponse.ok || (balancesResponse && !balancesResponse.ok)) {
          throw new Error("Leave details could not be loaded.");
        }
        const requests = (await requestsResponse.json()) as LeaveRequestResponse[];
        const entitlements = (await entitlementsResponse.json()) as EntitlementResponse[];
        const loadedBalances = balancesResponse ? (await balancesResponse.json()) as ColleagueBalance[] : [];
        if (!active) return;
        setLeave(
          requests.map((item) => ({
            id: item.id,
            name: item.employeeName,
            start: item.startDate,
            end: item.endDate,
            dayPeriod: item.dayPeriod ?? "FULL_DAY",
            kind:
              item.status === "APPROVED" && item.leaveType === "TOIL"
                ? "toil"
                : item.status === "APPROVED"
                  ? "annual"
                  : item.status === "PENDING_REVIEW"
                    ? "pending_review"
                    : item.status === "REJECTED"
                      ? "rejected"
                      : "pending",
            status: item.status,
          })),
        );
        setPendingReview(requests.filter((item) => item.status === "PENDING_REVIEW" || item.status === "PENDING"));
        setBalances(loadedBalances);
        setTeamEntitlements(entitlements);
        setLoadedPracticeId(selectedPracticeId);
        setSelectedEmployeeId((current) =>
          entitlements.some((item) => item.employeeId === current) ? current : "",
        );
        setCanManage(manager);
      } catch (error) {
        console.error("Leave page could not load data.", error);
        if (active) {
          setRequestMessage(error instanceof Error ? error.message : "Could not load the leave calendar.");
          setPersonalSummary(null);
          setPersonalError("Your leave summary could not be loaded. Please try again.");
        }
      }
    }
    void loadLeaveData();
    return () => {
      active = false;
    };
  }, [selectedPracticeId, canSelectPractice, refreshKey]);

  const availableEntitlements = loadedPracticeId === selectedPracticeId ? teamEntitlements : [];
  const selectedEmployee = availableEntitlements.find((item) => item.employeeId === selectedEmployeeId);
  const selectedBalance = balances.find((item) => item.employeeId === selectedEmployeeId);
  const year = new Date().getFullYear();
  const formatHours = (hours: number) => new Intl.NumberFormat("en-GB", {
    maximumFractionDigits: 2,
  }).format(hours);

  const days = useMemo(() => {
    const first = monthStart(visibleMonth);
    const offset = (first.getDay() + 6) % 7;
    const gridStart = new Date(first);
    gridStart.setDate(first.getDate() - offset);
    return Array.from({ length: 42 }, (_, index) => {
      const date = new Date(gridStart);
      date.setDate(gridStart.getDate() + index);
      return date;
    });
  }, [visibleMonth]);

  function changeMonth(offset: number) {
    setVisibleMonth((current) => new Date(current.getFullYear(), current.getMonth() + offset, 1));
  }

  async function submitRequest(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setRequestMessage("");
    if (canSelectPractice && !selectedPracticeId) {
      setRequestMessage("Choose a practice before requesting time off.");
      return;
    }
    if (!requestStart || !requestEnd || requestEnd < requestStart) {
      setRequestMessage("Choose a valid start and end date.");
      return;
    }
    if (requestPeriod !== "FULL_DAY" && requestStart !== requestEnd) {
      setRequestMessage("AM or PM leave must be for a single date.");
      return;
    }

    try {
      await initializeKeycloak();
      const keycloak = getKeycloak();
      await keycloak.updateToken(30);
      const response = await fetch(`${apiBase}/api/v1/leave`, {
        method: "POST",
        headers: {
          Authorization: `Bearer ${keycloak.token ?? ""}`,
          "Content-Type": "application/json",
        },
        body: JSON.stringify({
          startDate: requestStart,
          endDate: requestEnd,
          leaveType: requestType,
          requestHours: Number(requestHours),
          dayPeriod: requestPeriod,
          comment: requestNote,
        }),
      });
      const result = await response.json().catch(() => ({}));
      if (!response.ok) {
        throw new Error(result.message ?? "Your leave request could not be saved.");
      }
      setVisibleMonth(monthStart(new Date(`${requestStart}T12:00:00`)));
      setRequestOpen(false);
      setRequestStart("");
      setRequestEnd("");
      setRequestType("ANNUAL");
      setRequestPeriod("FULL_DAY");
      setRequestHours("8");
      setRequestNote("");
      setShowAll(false);
      setRefreshKey((value) => value + 1);
      setRequestMessage("Leave request saved. It will appear in the calendar and may be sent for manager review.");
    } catch (error) {
      setRequestMessage(
        error instanceof Error ? error.message : "Your leave request could not be saved.",
      );
    }
  }

  async function updateRequestStatus(requestId: string, status: "APPROVED" | "REJECTED") {
    try {
      await initializeKeycloak();
      const keycloak = getKeycloak();
      await keycloak.updateToken(30);
      const response = await fetch(`${apiBase}/api/v1/leave/requests/${requestId}/status`, {
        method: "PUT",
        headers: {
          Authorization: `Bearer ${keycloak.token ?? ""}`,
          "Content-Type": "application/json",
        },
        body: JSON.stringify({ status, managerNote: `Reviewed by ${keycloak.idTokenParsed?.preferred_username ?? "practice manager"}` }),
      });
      const result = await response.json().catch(() => ({}));
      if (!response.ok) {
        throw new Error(result.message ?? "The leave request could not be updated.");
      }
      setRefreshKey((value) => value + 1);
      setRequestMessage(`Leave request ${status === "APPROVED" ? "approved" : "rejected"}.`);
    } catch (error) {
      setRequestMessage(
        error instanceof Error ? error.message : "The leave request could not be updated.",
      );
    }
  }

  async function updateEntitlement(employeeId: string, entitlement: EntitlementResponse) {
    try {
      await initializeKeycloak();
      const keycloak = getKeycloak();
      await keycloak.updateToken(30);
      const response = await fetch(`${apiBase}/api/v1/leave/entitlements/${employeeId}`, {
        method: "PUT",
        headers: {
          Authorization: `Bearer ${keycloak.token ?? ""}`,
          "Content-Type": "application/json",
        },
        body: JSON.stringify({
          annualLeaveDays: Number(entitlement.annualLeaveDays),
          annualLeaveHours: Number(entitlement.annualLeaveHours),
          overtimeHours: Number(entitlement.overtimeHours),
        }),
      });
      const result = await response.json().catch(() => ({}));
      if (!response.ok) {
        throw new Error(result.message ?? "The entitlement could not be updated.");
      }
      setRefreshKey((value) => value + 1);
      setRequestMessage("Leave entitlement saved.");
    } catch (error) {
      setRequestMessage(
        error instanceof Error ? error.message : "The entitlement could not be updated.",
      );
    }
  }

  return (
    <section className="leave-page">
      <header className="leave-heading">
        <div>
          <p className="leave-eyebrow">TEAM PLANNING</p>
          <h1>Holiday calendar</h1>
          <p className="leave-description">
            See colleagues&apos; approved time off and choose dates that work for your team.
          </p>
        </div>
        <button className="leave-request-button" onClick={() => setRequestOpen(true)} type="button">
          <span aria-hidden="true">＋</span> Request time off
        </button>
      </header>

      <section className="my-6 rounded-2xl border border-slate-200 bg-white p-5 shadow-sm" aria-label="Your leave summary">
        <h2 className="text-lg font-semibold text-emerald-950">Your leave summary ({year})</h2>
        {personalError ? (
          <p className="mt-3 text-sm text-red-700" role="alert">{personalError}</p>
        ) : !personalSummary ? (
          <p className="mt-3 text-sm text-slate-600" role="status">Loading your leave summary…</p>
        ) : (
          <>
            <div className="mt-4 grid gap-3 sm:grid-cols-2 lg:grid-cols-4">
              <article className="rounded-xl border border-slate-200 p-4">
                <p className="text-sm text-slate-600">Annual leave credited</p>
                <p className="mt-2 text-xl font-semibold">{formatHours(personalSummary.annualLeaveDays)} days</p>
                <p className="mt-1 text-xs text-slate-500">{formatHours(personalSummary.annualLeaveHours)} hours</p>
              </article>
              <article className="rounded-xl border border-slate-200 p-4">
                <p className="text-sm text-slate-600">Annual leave taken</p>
                <p className="mt-2 text-xl font-semibold">{personalSummary.annualCrossesYear ? "Unavailable" : `${formatHours(personalSummary.annualTakenHours)} hours`}</p>
                <p className="mt-1 text-xs text-slate-500">Approved leave completed before today.</p>
              </article>
              <article className="rounded-xl border border-slate-200 p-4">
                <p className="text-sm text-slate-600">Annual leave remaining</p>
                <p className="mt-2 text-xl font-semibold">{personalSummary.annualRemainingHours === null ? "Unavailable" : `${formatHours(personalSummary.annualRemainingHours)} hours`}</p>
                <p className="mt-1 text-xs text-slate-500">{formatHours(personalSummary.annualBookedHours)} hours approved and still to take.</p>
              </article>
              <article className="rounded-xl border border-slate-200 p-4">
                <p className="text-sm text-slate-600">Estimated overtime remaining</p>
                <p className="mt-2 text-xl font-semibold">{formatHours(personalSummary.overtimeRemainingHours)} hours</p>
                <p className="mt-1 text-xs text-slate-500">{formatHours(personalSummary.overtimeHours)} hours recorded; {formatHours(personalSummary.toilBookedHours)} hours booked as time in lieu.</p>
              </article>
            </div>
            <p className="mt-3 text-sm text-slate-600">
              Approved bookings are included; pending time-in-lieu requests also reserve available hours.
              {personalSummary.annualCrossesYear && " Annual figures are unavailable because approved leave crosses a calendar year."}
            </p>
          </>
        )}
      </section>

      <section className="leave-calendar-card" aria-label="Team holiday calendar">
        <div className="leave-calendar-toolbar">
          <button
            className="leave-today-button"
            onClick={() => setVisibleMonth(monthStart(new Date()))}
            type="button"
          >
            Today
          </button>
          <div className="leave-month-controls">
            <button
              aria-label="Previous month"
              className="leave-month-arrow"
              onClick={() => changeMonth(-1)}
              type="button"
            >
              ‹
            </button>
            <button
              aria-label="Next month"
              className="leave-month-arrow"
              onClick={() => changeMonth(1)}
              type="button"
            >
              ›
            </button>
            <h2>{formatMonth(visibleMonth)}</h2>
          </div>
          <div className="leave-legend">
            <span><i className="leave-legend-approved" /> Approved</span>
            <span><i className="leave-legend-pending" /> Pending</span>
            <span><i className="leave-legend-warning" /> Review</span>
          </div>
        </div>

        {requestMessage && (
          <p className="leave-feedback" role="status">{requestMessage}</p>
        )}

        <div className="leave-calendar-scroll">
          <div className="leave-calendar-grid">
            {shortWeekdays.map((day) => (
              <div className="leave-weekday" key={day}>
                {day}
              </div>
            ))}
            {days.map((date) => {
              const key = dateKey(date);
              const dayLeave = leave.filter((item) => item.start <= key && item.end >= key);
              const visibleEvents = showAll ? dayLeave : dayLeave.slice(0, 2);
              const isCurrentMonth = date.getMonth() === visibleMonth.getMonth();
              const isToday = key === dateKey(new Date());
              return (
                <div
                  className={`leave-day${isCurrentMonth ? "" : " outside"}${isToday ? " today" : ""}`}
                  key={key}
                >
                  <span className="leave-day-number">
                    {date.getDate()}
                    {isToday && <span className="leave-today-label">Today</span>}
                  </span>
                  <div className="leave-day-events">
                    {visibleEvents.map((item) => (
                      <div
                        className={`leave-event ${item.kind}${
                          item.start === key ? " event-start" : ""
                        }${item.end === key ? " event-end" : ""}`}
                        key={item.id}
                        title={`${item.name} · ${item.dayPeriod === "FULL_DAY" ? "Full day" : item.dayPeriod} · ${item.status}`}
                      >
                        {item.start === key ? `${item.name}${item.dayPeriod === "FULL_DAY" ? "" : ` (${item.dayPeriod})`}` : "\u00a0"}
                        {item.kind === "pending" && item.start === key && (
                          <span className="leave-event-status">Pending</span>
                        )}
                        {item.kind === "pending_review" && item.start === key && (
                          <span className="leave-event-status">Review</span>
                        )}
                      </div>
                    ))}
                    {!showAll && dayLeave.length > visibleEvents.length && (
                      <button
                        className="leave-more"
                        onClick={() => setShowAll(true)}
                        type="button"
                      >
                        +{dayLeave.length - visibleEvents.length} more
                      </button>
                    )}
                  </div>
                </div>
              );
            })}
          </div>
        </div>
        <p className="leave-calendar-note">
          Approved absences are visible to the team. If two colleagues overlap on the same dates,
          a third request is marked for review before it is approved.
        </p>
      </section>

      {canManage && (
        <section className="leave-manager-panel" aria-label="Leave review">
          <div className="leave-manager-header">
            <h2>Manager review</h2>
          </div>
          <p className="mt-2 text-sm text-amber-800">Automatic approval after five working days is not yet available. Requests require an authorised reviewer.</p>
          {pendingReview.length === 0 ? (
            <p className="leave-empty-state">No leave requests are waiting for manager review.</p>
          ) : (
            <div className="leave-review-list">
              {pendingReview.map((request) => (
                <article className="leave-review-card" key={request.id}>
                  <div>
                    <strong>{request.employeeName}</strong>
                    <p>
                      {request.leaveType} · {request.startDate} to {request.endDate} · {request.dayPeriod === "FULL_DAY" ? "Full day" : request.dayPeriod} · {request.requestHours} hrs
                    </p>
                    {request.comment && <p>{request.comment}</p>}
                  </div>
                  <div className="leave-review-actions">
                    <button
                      className="leave-request-button"
                      onClick={() => updateRequestStatus(request.id, "APPROVED")}
                      type="button"
                    >
                      Approve
                    </button>
                    <button
                      className="leave-modal-close"
                      onClick={() => updateRequestStatus(request.id, "REJECTED")}
                      type="button"
                    >
                      Reject
                    </button>
                  </div>
                </article>
              ))}
            </div>
          )}

          <div className="mt-8 border-t border-slate-200 pt-6">
            <h3 className="text-lg font-semibold text-emerald-950">Colleague leave balances</h3>
            <label className="mt-4 block max-w-md text-sm font-medium text-slate-700" htmlFor="leave-colleague">
              Select a colleague
              <select
                className="mt-2 block min-h-11 w-full rounded-lg border border-slate-300 bg-white px-3"
                id="leave-colleague"
                onChange={(event) => setSelectedEmployeeId(event.target.value)}
                value={selectedEmployee?.employeeId ?? ""}
              >
                <option value="">Select a colleague</option>
                {teamEntitlements.map((item) => (
                  <option key={item.employeeId} value={item.employeeId}>{item.employeeName}</option>
                ))}
              </select>
            </label>
            {loadedPracticeId === selectedPracticeId && availableEntitlements.length === 0 && (
              <p className="mt-3 text-sm text-slate-600">No colleague entitlements are available for this practice.</p>
            )}
            {selectedEmployee && selectedBalance && (
              <div className="mt-5 space-y-5">
                <div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-3">
                  <div className="rounded-xl border border-slate-200 bg-white p-4">
                    <p className="text-sm text-slate-600">Annual leave balance ({year})</p>
                    <p className="mt-2 text-xl font-semibold text-emerald-950">
                      {selectedBalance.annualRemainingHours === null ? "Unavailable" : `${formatHours(selectedBalance.annualRemainingHours)} hours`}
                    </p>
                    <p className="mt-1 text-xs text-slate-500">
                      {formatHours(selectedEmployee.annualLeaveDays)} days / {formatHours(selectedEmployee.annualLeaveHours)} hours credited.
                      {!selectedBalance.annualCrossesYear && ` ${formatHours(selectedBalance.annualBookedHours)} hours approved and booked.`}
                    </p>
                  </div>
                  <div className="rounded-xl border border-slate-200 bg-white p-4">
                    <p className="text-sm text-slate-600">Time in lieu booked</p>
                    <p className="mt-2 text-xl font-semibold text-emerald-950">{formatHours(selectedBalance.toilBookedHours)} hours</p>
                    <p className="mt-1 text-xs text-slate-500">All approved time in lieu, including future bookings.</p>
                  </div>
                  <div className="rounded-xl border border-slate-200 bg-white p-4">
                    <p className="text-sm text-slate-600">Estimated overtime remaining</p>
                    <p className="mt-2 text-xl font-semibold text-emerald-950">{formatHours(selectedBalance.overtimeRemainingHours)} hours</p>
                    <p className="mt-1 text-xs text-slate-500">
                      {formatHours(selectedBalance.overtimeHours)} hours credited, less approved time in lieu.
                    </p>
                  </div>
                </div>
                <p className="text-sm text-slate-600">
                  Balances include approved bookings and exclude pending requests.
                  {selectedBalance.annualCrossesYear && " Annual balance cannot be calculated because a request crosses the calendar year."}
                </p>
                <details className="rounded-xl border border-slate-200 bg-slate-50 p-4">
                  <summary className="cursor-pointer text-sm font-semibold text-slate-800">Edit entitlements</summary>
                  <form
                    className="mt-4 grid gap-4 sm:grid-cols-3"
                    onSubmit={(event) => {
                      event.preventDefault();
                      void updateEntitlement(selectedEmployee.employeeId, selectedEmployee);
                    }}
                  >
                    {([
                      ["annualLeaveDays", "Annual leave days"],
                      ["annualLeaveHours", "Annual leave hours"],
                      ["overtimeHours", "Manual overtime credit (hours)"],
                    ] as const).map(([field, label]) => (
                      <label className="text-sm font-medium text-slate-700" key={field}>
                        {label}
                        <input
                          className="mt-2 block min-h-11 w-full rounded-lg border border-slate-300 bg-white px-3"
                          min="0"
                          onChange={(event) =>
                            setTeamEntitlements((current) =>
                              current.map((entry) =>
                                entry.employeeId === selectedEmployee.employeeId
                                  ? { ...entry, [field]: event.target.valueAsNumber }
                                  : entry,
                              ),
                            )
                          }
                          required
                          step="0.01"
                          type="number"
                          value={Number.isNaN(selectedEmployee[field]) ? "" : selectedEmployee[field]}
                        />
                      </label>
                    ))}
                    <div className="sm:col-span-3">
                      <button className="rounded-lg bg-emerald-700 px-4 py-2 text-sm font-semibold text-white hover:bg-emerald-800" type="submit">
                        Save entitlements
                      </button>
                    </div>
                  </form>
                </details>
              </div>
            )}
          </div>
        </section>
      )}

      {requestOpen && (
        <div className="leave-modal-backdrop" role="presentation">
          <section
            aria-labelledby="leave-request-title"
            aria-modal="true"
            className="leave-modal"
            role="dialog"
          >
            <div className="leave-modal-heading">
              <div>
                <p className="leave-eyebrow">PLAN AHEAD</p>
                <h2 id="leave-request-title">Request time off</h2>
              </div>
              <button
                aria-label="Close request form"
                className="leave-modal-close"
                onClick={() => setRequestOpen(false)}
                type="button"
              >
                ×
              </button>
            </div>
            <p className="leave-modal-description">
              Check the team calendar, then choose the dates you&apos;d like to request.
            </p>
            <form className="leave-request-form" onSubmit={submitRequest}>
              <label>
                Start date
                <input
                  onChange={(event) => setRequestStart(event.target.value)}
                  required
                  type="date"
                  value={requestStart}
                />
              </label>
              <label>
                End date
                <input
                  min={requestStart || undefined}
                  onChange={(event) => setRequestEnd(event.target.value)}
                  required
                  type="date"
                  value={requestEnd}
                />
              </label>
              <label>
                Leave type
                <select onChange={(event) => setRequestType(event.target.value as LeaveType)} value={requestType}>
                  <option value="ANNUAL">Annual leave</option>
                  <option value="TOIL">Time in lieu</option>
                </select>
              </label>
              <label>
                Time of day
                <select value={requestPeriod} onChange={(event) => {
                  const period = event.target.value as DayPeriod;
                  setRequestPeriod(period);
                  if (period !== "FULL_DAY" && requestStart) setRequestEnd(requestStart);
                }}>
                  <option value="FULL_DAY">Full day</option>
                  <option value="AM">AM</option>
                  <option value="PM">PM</option>
                </select>
              </label>
              {requestPeriod === "FULL_DAY" ? <label>
                Hours requested
                <input
                  min="0.5"
                  onChange={(event) => setRequestHours(event.target.value)}
                  step="0.5"
                  type="number"
                  value={requestHours}
                />
              </label> : <p className="leave-form-note">Hours are calculated from the practice&apos;s saved {requestPeriod} times when you submit. Half-day leave must be for one date.</p>}
              <label>
                Notes
                <textarea
                  onChange={(event) => setRequestNote(event.target.value)}
                  placeholder="Optional notes for the manager"
                  rows={3}
                  value={requestNote}
                />
              </label>
              {requestMessage && <p className="leave-form-error" role="alert">{requestMessage}</p>}
              <button className="leave-request-button leave-submit-button" type="submit">
                Send request for review
              </button>
              <p className="leave-form-note">
                If the team is already busy across the requested dates, the request is held for manager review.
              </p>
            </form>
          </section>
        </div>
      )}
    </section>
  );
}
