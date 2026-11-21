export type RotaRole = "DENTIST" | "DENTAL_NURSE" | "TRAINEE_DENTAL_NURSE" | "HEAD_NURSE" | "DENTAL_RECEPTIONIST";

export type RotaColleague = {
  id: string;
  name: string;
  role: RotaRole;
  contractType: "FULL_TIME" | "PART_TIME" | null;
  agreedWorkingDays: number[];
};

export type RotaAbsence = { colleagueId: string; startDate: string; endDate: string };
