export const STAFF_ROLES = [
  "DENTIST",
  "DENTAL_NURSE",
  "PRACTICE_MANAGER",
  "RECEPTIONIST",
  "EMPLOYER",
  "ADMIN",
] as const;

export type StaffRole = (typeof STAFF_ROLES)[number];
