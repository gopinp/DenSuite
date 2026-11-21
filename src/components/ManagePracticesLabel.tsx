"use client";

import { useEffect, useState } from "react";
import { hasAnyRealmRole, initializeKeycloak } from "../lib/keycloak";

export default function ManagePracticesLabel() {
  const [singular, setSingular] = useState(false);

  useEffect(() => {
    initializeKeycloak()
      .then(() => {
        setSingular(
          hasAnyRealmRole("PRACTICE_MANAGER") && !hasAnyRealmRole("EMPLOYER"),
        );
      })
      .catch(() => setSingular(false));
  }, []);

  return <>{singular ? "Manage practice" : "Manage practices"}</>;
}
