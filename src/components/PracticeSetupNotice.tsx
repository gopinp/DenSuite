"use client";

import Link from "next/link";
import { useEffect, useState } from "react";
import { getKeycloak, hasAnyRealmRole, initializeKeycloak } from "../lib/keycloak";
import { readPracticeResponse } from "../lib/practice-response";

const apiBase = process.env.NEXT_PUBLIC_DENTSTAFF_API_URL ?? "http://localhost:8085";

export default function PracticeSetupNotice() {
  const [notice, setNotice] = useState<"loading" | "setup" | "error" | "hidden">("loading");
  const [message, setMessage] = useState("");

  useEffect(() => {
    let active = true;
    async function load() {
      try {
        await initializeKeycloak();
        const keycloak = getKeycloak();
        if (!hasAnyRealmRole("EMPLOYER")) {
          if (active) setNotice("hidden");
          return;
        }
        await keycloak.updateToken(30);
        const response = await fetch(`${apiBase}/api/v1/accounts/practices`, {
          headers: { Authorization: `Bearer ${keycloak.token}` },
        });
        const result = await readPracticeResponse<{ practices: unknown[] }>(response);
        if (active) setNotice(result.practices.length ? "hidden" : "setup");
      } catch (error) {
        if (active) {
          setMessage(error instanceof Error
            ? error.message
            : "Your practice setup status could not be loaded.");
          setNotice("error");
        }
      }
    }
    void load();
    return () => {
      active = false;
    };
  }, []);

  if (notice === "loading" || notice === "hidden") return null;
  if (notice === "error") {
    return <p className="mb-6 rounded-xl border border-rose-200 bg-rose-50 p-4 text-sm text-rose-900" role="alert">
      {message}
    </p>;
  }

  return (
    <section className="mb-6 flex flex-wrap items-center justify-between gap-4 rounded-2xl border border-emerald-200 bg-emerald-50 p-5">
      <div>
        <h2 className="font-semibold text-emerald-950">Set up your practice locations</h2>
        <p className="mt-1 max-w-2xl text-sm leading-6 text-emerald-900">
          Add the practice name and address covered by your Den Suite license, then invite a manager.
          You can complete this after creating your owner account.
        </p>
      </div>
      <Link className="inline-flex min-h-10 items-center rounded-lg bg-emerald-700 px-4 text-sm font-semibold text-white hover:bg-emerald-800"
        href="/hr/practices">
        Register practice
      </Link>
    </section>
  );
}
