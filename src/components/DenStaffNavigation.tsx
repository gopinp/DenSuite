"use client";

import Link from "next/link";

export default function DenStaffNavigation({ pathname, canManage }: { pathname: string; canManage: boolean }) {
  const links = [
    { href: "/hr/overtime", title: "Overtime", text: "Record hours for pay or time in lieu." },
    { href: "/hr/leave", title: "Leave", text: "Request and view time off." },
    { href: "/hr/payroll", title: "Payroll", text: "View payroll information." },
    ...(canManage ? [{ href: "/hr/employees/manage", title: "Employee management", text: "Invite and manage colleagues." }] : []),
  ];

  return (
    <section className="mb-7 space-y-4">
      <div>
        <p className="text-xs font-semibold uppercase tracking-[0.15em] text-emerald-700">DEN STAFF</p>
        <h1 className="mt-2 text-2xl font-semibold text-emerald-950">Den Staff</h1>
      </div>
      <nav aria-label="Den Staff sections" className="overflow-x-auto pb-2">
        <div className="flex min-w-max gap-3">
          {links.map((item) => {
            const active = pathname === item.href;
            return (
              <Link
                aria-current={active ? "page" : undefined}
                className={`w-52 shrink-0 rounded-2xl border p-4 shadow-sm transition focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-emerald-700 ${active ? "border-emerald-700 bg-emerald-50" : "border-slate-200 bg-white hover:border-emerald-300"}`}
                href={item.href}
                key={item.href}
              >
                <span className="block text-base font-semibold text-emerald-950">{item.title}</span>
                <span className="mt-2 block text-sm text-slate-600">{item.text}</span>
              </Link>
            );
          })}
        </div>
      </nav>
    </section>
  );
}
