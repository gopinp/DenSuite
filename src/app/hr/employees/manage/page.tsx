"use client";

import Link from "next/link";
import { useEffect, useState, type FormEvent } from "react";
import { getKeycloak, hasAnyRealmRole, initializeKeycloak } from "../../../../lib/keycloak";
import { usePracticeContext } from "../../../../components/PracticeContext";
import TeamInvitations from "../../../../components/TeamInvitations";
import { readPracticeResponse } from "../../../../lib/practice-response";

type Practice = { id: string; name: string; nextEmployeeNumber: string; headNurseAssignedOrInvited: boolean };
type PracticesResponse = { practices: Practice[] };
type Invitation = { code: string; practiceName: string; expiresAt: string; employeeNumber: string };
type EmployeeDirectoryRecord = {
  id: string;
  username: string;
  email: string;
  firstName: string | null;
  lastName: string | null;
  jobRole: string | null;
  employeeNumber: string | null;
  contractType: string | null;
  contractHoursPerWeek: number | null;
  annualLeaveDays: number | null;
  practiceName: string | null;
  practiceId: string | null;
  canEditProfile: boolean;
  agreedWorkingDays: number[];
  gdcNumber: string | null;
};

const weekdays = ["Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday"];

const roleLabels: Record<string, string> = {
  DENTIST: "Dentist",
  DENTAL_NURSE: "Dental nurse",
  TRAINEE_DENTAL_NURSE: "Trainee dental nurse",
  HEAD_NURSE: "Dental head nurse",
  DENTAL_RECEPTIONIST: "Dental receptionist",
  PRACTICE_MANAGER: "Practice manager",
};

const contractLabels: Record<string, string> = {
  FULL_TIME: "Full time",
  PART_TIME: "Part time",
};

const apiBase = process.env.NEXT_PUBLIC_DENTSTAFF_API_URL ?? "http://localhost:8085";

export default function EmployeesPage() {
  const [canManage, setCanManage] = useState<boolean | null>(null);

  useEffect(() => {
    initializeKeycloak()
      .then(() => {
        setCanManage(hasAnyRealmRole("EMPLOYER") || hasAnyRealmRole("PRACTICE_MANAGER"));
      })
      .catch(() => setCanManage(false));
  }, []);

  if (canManage === null) {
    return <p className="text-sm text-slate-500" role="status">Loading…</p>;
  }

  return canManage ? <ManageEmployees /> : (
    <p className="text-sm text-slate-600" role="alert">Employee management is available to practice owners and managers.</p>
  );
}

function ManageEmployees() {
  const { selectedPracticeId, setSelectedPracticeId } = usePracticeContext();
  const [practices, setPractices] = useState<Practice[]>([]);
  const [practiceId, setPracticeId] = useState("");
  const [invitation, setInvitation] = useState<Invitation | null>(null);
  const [jobRole, setJobRole] = useState("DENTIST");
  const [inviteEmail, setInviteEmail] = useState("");
  const [employeeNumber, setEmployeeNumber] = useState("");
  const [refreshKey, setRefreshKey] = useState(0);
  const [message, setMessage] = useState("");
  const [loading, setLoading] = useState(true);
  const [submitting, setSubmitting] = useState(false);
  const [employees, setEmployees] = useState<EmployeeDirectoryRecord[]>([]);
  const [employeeLoading, setEmployeeLoading] = useState(true);
  const [selectedEmployeeId, setSelectedEmployeeId] = useState("");
  const [viewedEmployeeId, setViewedEmployeeId] = useState("");
  const [editingEmployeeId, setEditingEmployeeId] = useState<string | null>(null);
  const [employeeError, setEmployeeError] = useState("");
  const [editingEmployeeFirstName, setEditingEmployeeFirstName] = useState("");
  const [editingEmployeeLastName, setEditingEmployeeLastName] = useState("");
  const [editingEmployeeEmail, setEditingEmployeeEmail] = useState("");
  const [editingEmployeeRole, setEditingEmployeeRole] = useState("DENTIST");
  const [editingEmployeeNumber, setEditingEmployeeNumber] = useState("");
  const [editingEmployeeContractType, setEditingEmployeeContractType] = useState("FULL_TIME");
  const [editingEmployeeContractHours, setEditingEmployeeContractHours] = useState("40");
  const [editingEmployeeAnnualLeaveDays, setEditingEmployeeAnnualLeaveDays] = useState("20");
  const [editingWorkingDays, setEditingWorkingDays] = useState<number[]>([]);
  const [editingGdcNumber, setEditingGdcNumber] = useState("");

  useEffect(() => {
    async function loadPractices() {
      try {
        await initializeKeycloak();
        const keycloak = getKeycloak();
        await keycloak.updateToken(30);
        const response = await fetch(`${apiBase}/api/v1/accounts/practices?refresh=${refreshKey}`, {
          headers: { Authorization: `Bearer ${keycloak.token}` },
        });
        const result = await readPracticeResponse<PracticesResponse>(response);
        const availablePractices = result.practices;
        setPractices(availablePractices);
        const selectedId = availablePractices.some((practice) => practice.id === selectedPracticeId)
          ? selectedPracticeId
          : "";
        setPracticeId(selectedId);
        if (selectedId) setSelectedPracticeId(selectedId);
      } catch (error) {
        setMessage(
          error instanceof Error
            ? error.message
            : "Could not load practices. Try again or contact your administrator.",
        );
      } finally {
        setLoading(false);
      }
    }
    void loadPractices();
  }, [selectedPracticeId, setSelectedPracticeId, refreshKey]);

  async function createInvitation(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setMessage("");
    setInvitation(null);
    setSubmitting(true);
    try {
      await initializeKeycloak();
      const keycloak = getKeycloak();
      await keycloak.updateToken(30);
      const response = await fetch(`${apiBase}/api/v1/accounts/invitations`, {
        method: "POST",
        headers: {
          Authorization: `Bearer ${keycloak.token}`,
          "Content-Type": "application/json",
        },
        body: JSON.stringify({
          practiceId,
          jobRole,
          email: inviteEmail,
          employeeNumber,
        }),
      });
      const result = await response.json();
      if (!response.ok) {
        throw new Error(result.message ?? "The invitation could not be created.");
      }
      setInvitation(result as Invitation);
      setInviteEmail("");
      setEmployeeNumber("");
      setRefreshKey((key) => key + 1);
    } catch (error) {
      setMessage(
        error instanceof Error
          ? error.message
          : "Could not create the invitation. Try again or contact your administrator.",
      );
    } finally {
      setSubmitting(false);
    }
  }

  async function loadEmployees() {
    if (!selectedPracticeId) {
      setEmployees([]);
      setEmployeeLoading(false);
      return;
    }

    setEmployeeLoading(true);
    try {
      await initializeKeycloak();
      const keycloak = getKeycloak();
      await keycloak.updateToken(30);
      const response = await fetch(`${apiBase}/api/v1/accounts/employees`, {
        headers: { Authorization: `Bearer ${keycloak.token ?? ""}` },
      });
      const result = await response.json();
      if (!response.ok) {
        throw new Error(result.message ?? "Employee profiles could not be loaded.");
      }
      const records = Array.isArray(result) ? (result as EmployeeDirectoryRecord[]) : [];
      setEmployees(records);
    } catch (error) {
      setMessage(
        error instanceof Error
          ? error.message
          : "Could not load your employee directory. Try again or contact your administrator.",
      );
      setEmployees([]);
    } finally {
      setEmployeeLoading(false);
    }
  }

  useEffect(() => {
    void loadEmployees();
  }, [selectedPracticeId, refreshKey]);

  function startEditingEmployee(employee: EmployeeDirectoryRecord) {
    setEmployeeError("");
    setEditingEmployeeId(employee.id);
    setEditingEmployeeFirstName(employee.firstName ?? "");
    setEditingEmployeeLastName(employee.lastName ?? "");
    setEditingEmployeeEmail(employee.email ?? "");
    setEditingEmployeeRole(employee.jobRole ?? "");
    setEditingEmployeeNumber(employee.employeeNumber ?? "");
    setEditingEmployeeContractType(employee.contractType ?? "FULL_TIME");
    setEditingEmployeeContractHours(
      employee.contractHoursPerWeek != null ? String(employee.contractHoursPerWeek) : "40",
    );
    setEditingEmployeeAnnualLeaveDays(
      employee.annualLeaveDays != null ? String(employee.annualLeaveDays) : "20",
    );
    setEditingWorkingDays(employee.agreedWorkingDays);
    setEditingGdcNumber(employee.gdcNumber ?? "");
    setMessage("");
  }

  async function saveEmployeeProfile(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (!editingEmployeeId) return;
    const employee = employees.find((item) => item.id === editingEmployeeId);
    if (editingEmployeeContractType === "FULL_TIME" && employee?.contractType === "PART_TIME"
      && employee.agreedWorkingDays.length > 0
      && !window.confirm("Changing to full time will remove this colleague's agreed working days. Continue?")) {
      return;
    }

    try {
      setSubmitting(true);
      setEmployeeError("");
      await initializeKeycloak();
      const keycloak = getKeycloak();
      await keycloak.updateToken(30);
      const response = await fetch(`${apiBase}/api/v1/accounts/employees/${editingEmployeeId}`, {
        method: "PUT",
        headers: {
          Authorization: `Bearer ${keycloak.token ?? ""}`,
          "Content-Type": "application/json",
        },
        body: JSON.stringify({
          firstName: editingEmployeeFirstName,
          lastName: editingEmployeeLastName,
          email: editingEmployeeEmail,
          jobRole: editingEmployeeRole,
          employeeNumber: editingEmployeeNumber,
          contractType: editingEmployeeContractType,
          contractHoursPerWeek: Number(editingEmployeeContractHours),
          annualLeaveDays: Number(editingEmployeeAnnualLeaveDays),
          agreedWorkingDays: editingEmployeeContractType === "PART_TIME" ? editingWorkingDays : [],
          gdcNumber: editingGdcNumber !== (employee?.gdcNumber ?? "") ? editingGdcNumber : undefined,
        }),
      });
      const result = await response.json().catch(() => ({}));
      if (!response.ok) {
        throw new Error(result.message ?? "The employee profile could not be updated.");
      }
      setEditingEmployeeId(null);
      setMessage("Employee details saved.");
      setRefreshKey((key) => key + 1);
    } catch (error) {
      setEmployeeError(
        error instanceof Error ? error.message : "The employee profile could not be updated.",
      );
    } finally {
      setSubmitting(false);
    }
  }

  async function copyInvitationCode() {
    if (!invitation) return;
    try {
      await navigator.clipboard.writeText(invitation.code);
      setMessage("Invite code copied. Share it with the employee; it can only be used once.");
    } catch {
      setMessage("Copy failed. Select and copy the invite code manually.");
    }
  }

  return (
    <section id="employee-management" className="space-y-7">
      <div>
        <p className="text-xs font-semibold uppercase tracking-[0.15em] text-emerald-700">
          DEN STAFF
        </p>
        <h1 className="mt-2 text-2xl font-semibold text-emerald-950">Employee management</h1>
        <p className="mt-2 max-w-xl text-sm leading-6 text-slate-600">
          Invite a dentist, dental nurse or dental receptionist with a private, single-use registration code.
        </p>
        <Link className="mt-3 inline-block text-sm font-semibold text-emerald-700 hover:text-emerald-900"
          href="/hr/practices">
          Manage practice locations and practice managers →
        </Link>
      </div>

      <div className="max-w-xl rounded-2xl border border-slate-200 bg-white p-6 shadow-sm">
        <h2 className="text-base font-semibold text-emerald-950">Create employee invite</h2>
        <p className="mt-2 text-sm leading-6 text-slate-600">
          The invite is tied to the selected practice, expires in seven days, and can only be used
          once. Share it directly with the colleague you are inviting.
        </p>

        {loading ? (
          <p className="mt-5 text-sm text-slate-500" role="status">Loading your practices…</p>
        ) : practices.length === 0 ? (
          <p className="mt-5 rounded-lg bg-slate-50 p-3 text-sm text-slate-600" role="status">
            {message || "No practices are available for this account."}
          </p>
        ) : (
          <form className="mt-5 space-y-4" onSubmit={createInvitation}>
            <label className="block text-sm font-medium text-slate-700" htmlFor="invite-practice">
              Practice
              <select
                className="mt-2 block min-h-11 w-full rounded-lg border border-slate-300 bg-white px-3 text-sm"
                id="invite-practice"
                onChange={(event) => {
                  setPracticeId(event.target.value);
                  setSelectedPracticeId(event.target.value);
                }}
                required
                value={practiceId}
              >
                <option value="">Select a practice</option>
                {practices.map((practice) => (
                  <option key={practice.id} value={practice.id}>{practice.name}</option>
                ))}
              </select>
            </label>
            <label className="block text-sm font-medium text-slate-700" htmlFor="invite-role">
              Role
              <select
                className="mt-2 block min-h-11 w-full rounded-lg border border-slate-300 bg-white px-3 text-sm"
                id="invite-role"
                onChange={(event) => {
                  setJobRole(event.target.value);
                }}
                required
                value={jobRole}
              >
                <option value="DENTIST">Dentist</option>
                <option value="DENTAL_NURSE">Dental nurse</option>
                <option value="TRAINEE_DENTAL_NURSE">Trainee dental nurse</option>
                <option value="HEAD_NURSE">Dental head nurse</option>
                <option value="DENTAL_RECEPTIONIST">Dental receptionist</option>
              </select>
            </label>
            {jobRole === "HEAD_NURSE" && practiceId
              && practices.find((practice) => practice.id === practiceId)?.headNurseAssignedOrInvited && (
              <p className="rounded-lg bg-amber-50 p-3 text-sm text-amber-900" role="alert">
                This practice already has a head nurse or a pending head nurse invitation. Only one is allowed.
              </p>
            )}
            <label className="block text-sm font-medium text-slate-700" htmlFor="invite-email">
              Colleague&apos;s email address
              <input
                autoComplete="off"
                className="mt-2 block min-h-11 w-full rounded-lg border border-slate-300 px-3 text-sm"
                id="invite-email"
                maxLength={254}
                onChange={(event) => setInviteEmail(event.target.value)}
                required
                type="email"
                value={inviteEmail}
              />
            </label>
            <label className="block text-sm font-medium text-slate-700" htmlFor="employee-number">
              Employee number (optional)
              <input
                autoComplete="off"
                className="mt-2 block min-h-11 w-full rounded-lg border border-slate-300 px-3 text-sm"
                id="employee-number"
                maxLength={30}
                onChange={(event) => setEmployeeNumber(event.target.value)}
                placeholder={practices.find((practice) => practice.id === practiceId)?.nextEmployeeNumber ?? ""}
                value={employeeNumber}
              />
              <span className="mt-1 block text-xs font-normal text-slate-500">
                Leave blank to use the suggested number, or enter the colleague&apos;s existing employee number.
              </span>
            </label>
            <button
              className="min-h-11 rounded-lg bg-emerald-700 px-4 py-2 text-sm font-semibold text-white hover:bg-emerald-800 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-emerald-700 disabled:cursor-not-allowed disabled:opacity-60"
              disabled={submitting || !practiceId}
              type="submit"
            >
              {submitting ? "Creating invite…" : "Create invite code"}
            </button>
          </form>
        )}

        {message && practices.length > 0 && (
          <p className="mt-4 rounded-lg bg-emerald-50 p-3 text-sm text-emerald-900" role="status">
            {message}
          </p>
        )}

        {invitation && (
          <div className="mt-5 rounded-xl border border-emerald-200 bg-emerald-50 p-4">
            <p className="text-sm font-semibold text-emerald-950">
              Invite created for {invitation.practiceName} (employee number {invitation.employeeNumber})
            </p>
            <code className="mt-3 block break-all rounded-lg bg-white px-3 py-3 font-mono text-sm text-emerald-950">
              {invitation.code}
            </code>
            <div className="mt-3 flex flex-wrap items-center justify-between gap-3">
              <p className="text-xs text-emerald-900">
                Expires {new Date(invitation.expiresAt).toLocaleString("en-GB")}
              </p>
              <button
                className="rounded-lg border border-emerald-300 bg-white px-3 py-2 text-xs font-semibold text-emerald-900 hover:bg-emerald-100"
                onClick={copyInvitationCode}
                type="button"
              >
                Copy code
              </button>
            </div>
            <p className="mt-3 text-xs leading-5 text-emerald-900">
              This code is shown only once. Send it privately to the intended employee.
            </p>
          </div>
        )}
      </div>

      <div className="mt-8 rounded-2xl border border-slate-200 bg-white p-6 shadow-sm">
        <div className="flex items-end justify-between gap-4">
          <div>
            <h2 className="text-lg font-semibold text-emerald-950">Registered employees</h2>
            <p className="mt-1 text-sm text-slate-600">
              Review the current colleague list and update their account details.
              Practice owners see colleagues across their practice group.
            </p>
          </div>
        </div>

        {employeeLoading ? (
          <p className="mt-5 text-sm text-slate-500" role="status">Loading employee records…</p>
        ) : employees.length === 0 ? (
          <p className="mt-5 rounded-lg bg-slate-50 p-3 text-sm text-slate-600" role="status">
            No registered employees are linked to this practice yet.
          </p>
        ) : (
          <div className="mt-5 space-y-4">
            <div className="flex flex-wrap items-end gap-3">
              <label className="min-w-64 flex-1 text-sm font-medium text-slate-700">
                Registered colleague
                <select
                  className="mt-2 block min-h-11 w-full rounded-lg border border-slate-300 bg-white px-3"
                  onChange={(event) => {
                    setSelectedEmployeeId(event.target.value);
                    setViewedEmployeeId("");
                    setEditingEmployeeId(null);
                    setEmployeeError("");
                  }}
                  value={selectedEmployeeId}
                >
                  <option value="">Select a registered colleague</option>
                  {employees.map((employee) => (
                    <option key={employee.id} value={employee.id}>
                      {[employee.firstName, employee.lastName].filter(Boolean).join(" ") || employee.email}
                      {" · "}{employee.email}{employee.practiceName ? ` · ${employee.practiceName}` : ""}
                    </option>
                  ))}
                </select>
              </label>
              <button
                className="min-h-11 rounded-lg bg-emerald-700 px-4 py-2 text-sm font-semibold text-white hover:bg-emerald-800 disabled:cursor-not-allowed disabled:opacity-60"
                disabled={!employees.some((employee) => employee.id === selectedEmployeeId)}
                onClick={() => { setViewedEmployeeId(selectedEmployeeId); setEditingEmployeeId(null); setEmployeeError(""); }}
                type="button"
              >
                View
              </button>
            </div>
            {employees.filter((employee) => employee.id === viewedEmployeeId).map((employee) => {
              const isEditing = editingEmployeeId === employee.id;
              return (
                <div
                  className="rounded-2xl border border-slate-200 bg-slate-50/60 p-4"
                  key={employee.id}
                >
                  <div className="flex flex-col gap-3 md:flex-row md:items-start md:justify-between">
                    <div>
                      <p className="text-base font-semibold text-emerald-950">
                        {employee.firstName || employee.lastName
                          ? `${employee.firstName ?? ""} ${employee.lastName ?? ""}`.trim()
                          : employee.email}
                      </p>
                      <p className="text-sm text-slate-600">{employee.email}</p>
                      {employee.practiceName && <p className="text-sm text-slate-600">{employee.practiceName}</p>}
                    </div>
                    {employee.canEditProfile ? <button
                      className="rounded-lg border border-emerald-200 bg-white px-3 py-2 text-sm font-semibold text-emerald-700 hover:bg-emerald-50"
                      onClick={() => startEditingEmployee(employee)}
                      type="button"
                    >
                      {isEditing ? "Editing…" : "Edit profile"}
                    </button> : <p className="text-sm text-slate-600">View only. Only the practice owner can edit your profile.</p>}
                  </div>

                  {!isEditing ? (
                    <dl className="mt-4 grid gap-3 text-sm text-slate-700 sm:grid-cols-2 xl:grid-cols-4">
                      <div className="rounded-xl border border-slate-200 bg-white p-3">
                        <dt className="text-xs uppercase tracking-wide text-slate-500">Role</dt>
                        <dd className="mt-2 font-medium">
                          {employee.jobRole ? roleLabels[employee.jobRole] ?? employee.jobRole : "Not set"}
                        </dd>
                      </div>
                      <div className="rounded-xl border border-slate-200 bg-white p-3">
                        <dt className="text-xs uppercase tracking-wide text-slate-500">Employee number</dt>
                        <dd className="mt-2 font-medium">{employee.employeeNumber ?? "Not set"}</dd>
                      </div>
                      <div className="rounded-xl border border-slate-200 bg-white p-3">
                        <dt className="text-xs uppercase tracking-wide text-slate-500">Contract</dt>
                        <dd className="mt-2 font-medium">
                          {employee.contractType ? contractLabels[employee.contractType] ?? employee.contractType : "Not set"}
                        </dd>
                      </div>
                      <div className="rounded-xl border border-slate-200 bg-white p-3">
                        <dt className="text-xs uppercase tracking-wide text-slate-500">Holiday allowance</dt>
                        <dd className="mt-2 font-medium">
                          {employee.annualLeaveDays != null ? `${employee.annualLeaveDays} days` : "Not set"}
                        </dd>
                      </div>
                      <div className="rounded-xl border border-slate-200 bg-white p-3 sm:col-span-2 xl:col-span-2">
                        <dt className="text-xs uppercase tracking-wide text-slate-500">Contract hours / week</dt>
                        <dd className="mt-2 font-medium">
                          {employee.contractHoursPerWeek != null ? `${employee.contractHoursPerWeek} hrs/week` : "Not set"}
                        </dd>
                      </div>
                      {employee.contractType === "PART_TIME" && (
                        <div className="rounded-xl border border-slate-200 bg-white p-3 sm:col-span-2">
                          <dt className="text-xs uppercase tracking-wide text-slate-500">Agreed working days</dt>
                          <dd className="mt-2 font-medium">
                            {employee.agreedWorkingDays.length
                              ? employee.agreedWorkingDays.map((day) => weekdays[day - 1]).join(", ")
                              : "Not set"}
                          </dd>
                        </div>
                      )}
                    </dl>
                  ) : (
                    <form className="mt-5 grid gap-4 rounded-xl border border-emerald-200 bg-emerald-50/40 p-4 md:grid-cols-2" onSubmit={saveEmployeeProfile}>
                      {employeeError && <p className="text-sm text-rose-700 md:col-span-2" role="alert">{employeeError}</p>}
                      <label className="text-sm font-medium text-slate-700">
                        First name
                        <input
                          className="mt-2 block min-h-11 w-full rounded-lg border border-slate-300 bg-white px-3"
                          onChange={(event) => setEditingEmployeeFirstName(event.target.value)}
                          type="text"
                          value={editingEmployeeFirstName}
                        />
                      </label>
                      <label className="text-sm font-medium text-slate-700">
                        Last name
                        <input
                          className="mt-2 block min-h-11 w-full rounded-lg border border-slate-300 bg-white px-3"
                          onChange={(event) => setEditingEmployeeLastName(event.target.value)}
                          type="text"
                          value={editingEmployeeLastName}
                        />
                      </label>
                      <label className="text-sm font-medium text-slate-700 md:col-span-2">
                        Email address
                        <input
                          className="mt-2 block min-h-11 w-full rounded-lg border border-slate-300 bg-white px-3"
                          onChange={(event) => setEditingEmployeeEmail(event.target.value)}
                          required
                          type="email"
                          value={editingEmployeeEmail}
                        />
                      </label>
                      <label className="text-sm font-medium text-slate-700">
                        Role
                        <select
                          className="mt-2 block min-h-11 w-full rounded-lg border border-slate-300 bg-white px-3"
                          disabled={employee.jobRole === "PRACTICE_MANAGER"}
                          onChange={(event) => setEditingEmployeeRole(event.target.value)}
                          value={editingEmployeeRole}
                        >
                          {!employee.jobRole && <option value="">Not set</option>}
                          <option value="DENTIST">Dentist</option>
                          <option value="DENTAL_NURSE">Dental nurse</option>
                          <option value="TRAINEE_DENTAL_NURSE">Trainee dental nurse</option>
                          <option value="HEAD_NURSE">Dental head nurse</option>
                          <option value="DENTAL_RECEPTIONIST">Dental receptionist</option>
                          {employee.jobRole === "PRACTICE_MANAGER" && <option value="PRACTICE_MANAGER">Practice manager</option>}
                        </select>
                      </label>
                      <label className="text-sm font-medium text-slate-700">
                        GDC registration number
                        <input
                          className="mt-2 block min-h-11 w-full rounded-lg border border-slate-300 bg-white px-3"
                          inputMode="numeric"
                          maxLength={6}
                          onChange={(event) => setEditingGdcNumber(event.target.value)}
                          pattern="[0-9]{5,6}"
                          value={editingGdcNumber}
                        />
                        <span className="mt-1 block text-xs text-slate-600">Required for dentists and qualified nurses; optional for trainees.</span>
                      </label>
                      {editingEmployeeRole === "HEAD_NURSE" && employee.jobRole !== "HEAD_NURSE"
                        && practices.find((practice) => practice.id === employee.practiceId)?.headNurseAssignedOrInvited && (
                        <p className="text-sm text-amber-900 md:col-span-2" role="alert">
                          This practice already has a head nurse or a pending head nurse invitation. Only one is allowed.
                        </p>
                      )}
                      <label className="text-sm font-medium text-slate-700">
                        Employee number
                        <input
                          className="mt-2 block min-h-11 w-full rounded-lg border border-slate-300 bg-white px-3"
                          onChange={(event) => setEditingEmployeeNumber(event.target.value)}
                          type="text"
                          value={editingEmployeeNumber}
                        />
                      </label>
                      <label className="text-sm font-medium text-slate-700">
                        Contract type
                        <select
                          className="mt-2 block min-h-11 w-full rounded-lg border border-slate-300 bg-white px-3"
                          onChange={(event) => setEditingEmployeeContractType(event.target.value)}
                          value={editingEmployeeContractType}
                        >
                          <option value="FULL_TIME">Full time</option>
                          <option value="PART_TIME">Part time</option>
                        </select>
                      </label>
                      {editingEmployeeContractType === "PART_TIME" && (
                        <fieldset className="rounded-lg border border-slate-200 bg-white p-3 md:col-span-2">
                          <legend className="px-1 text-sm font-medium text-slate-700">Agreed working days</legend>
                          <p className="mb-3 text-xs text-slate-600">Select the colleague&apos;s usual agreed days, if known. This does not change leave calculations.</p>
                          <div className="flex flex-wrap gap-3">
                            {weekdays.map((day, index) => (
                              <label className="flex items-center gap-2 text-sm text-slate-700" key={day}>
                                <input
                                  checked={editingWorkingDays.includes(index + 1)}
                                  onChange={(event) => setEditingWorkingDays((current) => event.target.checked
                                    ? [...current, index + 1].sort((a, b) => a - b)
                                    : current.filter((value) => value !== index + 1))}
                                  type="checkbox"
                                />
                                {day}
                              </label>
                            ))}
                          </div>
                        </fieldset>
                      )}
                      <label className="text-sm font-medium text-slate-700">
                        Contract hours per week
                        <input
                          className="mt-2 block min-h-11 w-full rounded-lg border border-slate-300 bg-white px-3"
                          min="1"
                          onChange={(event) => setEditingEmployeeContractHours(event.target.value)}
                          step="0.5"
                          type="number"
                          value={editingEmployeeContractHours}
                        />
                      </label>
                      <label className="text-sm font-medium text-slate-700">
                        Holiday allowance (days)
                        <input
                          className="mt-2 block min-h-11 w-full rounded-lg border border-slate-300 bg-white px-3"
                          min="0"
                          onChange={(event) => setEditingEmployeeAnnualLeaveDays(event.target.value)}
                          step="0.5"
                          type="number"
                          value={editingEmployeeAnnualLeaveDays}
                        />
                      </label>

                      <div className="md:col-span-2 flex flex-wrap items-center gap-3">
                        <button
                          className="rounded-lg bg-emerald-700 px-4 py-2.5 text-sm font-semibold text-white hover:bg-emerald-800 disabled:cursor-not-allowed disabled:opacity-60"
                          disabled={submitting}
                          type="submit"
                        >
                          {submitting ? "Saving…" : "Save employee details"}
                        </button>
                        <button
                          className="rounded-lg border border-slate-300 bg-white px-4 py-2.5 text-sm font-semibold text-slate-700 hover:bg-slate-50"
                          onClick={() => setEditingEmployeeId(null)}
                          type="button"
                        >
                          Cancel
                        </button>
                      </div>
                    </form>
                  )}
                  {employee.canEditProfile && employee.jobRole != null && ["DENTAL_NURSE", "TRAINEE_DENTAL_NURSE", "HEAD_NURSE", "DENTAL_RECEPTIONIST", "PRACTICE_MANAGER"].includes(employee.jobRole) && (
                    <HourlyRate employeeId={employee.id} />
                  )}
                </div>
              );
            })}
          </div>
        )}
      </div>

      <div className="mt-8">
        <TeamInvitations
          emptyText="No colleague invitations yet."
          kind="EMPLOYEE_CODE"
          onChanged={() => setRefreshKey((key) => key + 1)}
          selectToView
          refreshKey={refreshKey}
          title="Colleague invitations"
        />
      </div>
    </section>
  );
}

function HourlyRate({ employeeId }: { employeeId: string }) {
  const [open, setOpen] = useState(false);
  const [rate, setRate] = useState("");
  const [savedRate, setSavedRate] = useState<number | null>(null);
  const [loaded, setLoaded] = useState(false);
  const [busy, setBusy] = useState(false);
  const [status, setStatus] = useState("");

  async function requestRate(method: "GET" | "PUT", clear = false) {
    setBusy(true);
    setStatus("");
    try {
      await initializeKeycloak();
      const keycloak = getKeycloak();
      await keycloak.updateToken(30);
      const response = await fetch(`${apiBase}/api/v1/accounts/employees/${employeeId}/hourly-rate`, {
        method,
        cache: "no-store",
        headers: {
          Authorization: `Bearer ${keycloak.token ?? ""}`,
          ...(method === "PUT" ? { "Content-Type": "application/json" } : {}),
        },
        ...(method === "PUT" ? { body: JSON.stringify(clear ? { clear: true } : { hourlyRate: Number(rate) }) } : {}),
      });
      const result = await response.json();
      if (!response.ok) throw new Error(result.message ?? "The hourly rate could not be processed.");
      const value = (result as { hourlyRate: number | null }).hourlyRate;
      setSavedRate(value);
      setRate(value == null ? "" : String(value));
      setLoaded(true);
      if (method === "PUT") setStatus(clear ? "Hourly rate removed." : "Hourly rate saved.");
    } catch (error) {
      setStatus(error instanceof Error ? error.message : "The hourly rate could not be processed.");
    } finally {
      setBusy(false);
    }
  }

  return (
    <div className="mt-4 border-t border-slate-200 pt-4">
      {!open ? (
        <button
          className="text-sm font-semibold text-emerald-700 hover:text-emerald-900"
          onClick={() => { setOpen(true); void requestRate("GET"); }}
          type="button"
        >
          View or edit confidential hourly rate
        </button>
      ) : (
        <div className="space-y-3">
          <p className="text-sm font-semibold text-emerald-950">Confidential hourly rate (GBP per hour)</p>
          <p className="text-xs text-slate-600">Available to authorised practice owners and managers. Rates are not used to calculate pay yet.</p>
          {busy && <p className="text-sm text-slate-500" role="status">Loading or saving hourly rate…</p>}
          {status && <p className="text-sm text-slate-700" role="status">{status}</p>}
          {loaded && (
            <form
              className="flex flex-wrap items-end gap-3"
              onSubmit={(event) => { event.preventDefault(); void requestRate("PUT"); }}
            >
              <label className="text-sm font-medium text-slate-700">
                Hourly rate (£)
                <input
                  className="mt-1 block min-h-11 w-40 rounded-lg border border-slate-300 bg-white px-3"
                  max="9999999.99"
                  min="0"
                  onChange={(event) => setRate(event.target.value)}
                  required
                  step="0.01"
                  type="number"
                  value={rate}
                />
              </label>
              <button className="rounded-lg bg-emerald-700 px-4 py-2.5 text-sm font-semibold text-white disabled:opacity-60" disabled={busy} type="submit">Save rate</button>
              {savedRate != null && (
                <button className="rounded-lg border border-slate-300 bg-white px-4 py-2.5 text-sm font-semibold text-slate-700 disabled:opacity-60" disabled={busy} onClick={() => void requestRate("PUT", true)} type="button">Remove rate</button>
              )}
            </form>
          )}
          <button className="text-sm font-semibold text-slate-600" onClick={() => { setOpen(false); setLoaded(false); setRate(""); setSavedRate(null); setStatus(""); }} disabled={busy} type="button">Close</button>
        </div>
      )}
    </div>
  );
}
