/** Den Scribe note shape. Mirrors ClinicalNote.java in services/denscribe. */

export type NoteEntry = {
  text: string;
  sources: string[];
  tooth?: string;
  surfaces?: string[];
};

export type ScribeNote = {
  subjective: { presenting_complaint: NoteEntry[]; history: NoteEntry[]; medical_history_updates: NoteEntry[] };
  objective: { extraoral: NoteEntry[]; intraoral: NoteEntry[]; tooth_findings: NoteEntry[] };
  assessment: { diagnoses: NoteEntry[] };
  treatment_provided: { procedures: NoteEntry[]; local_anaesthetic: NoteEntry[] };
  plan: {
    options_discussed: NoteEntry[];
    consent: NoteEntry[];
    treatment_plan: NoteEntry[];
    advice_given: NoteEntry[];
    next_visit: NoteEntry[];
  };
  needs_checking: NoteEntry[];
};

export type SectionKey = Exclude<keyof ScribeNote, "needs_checking">;

export const NOTE_SECTIONS: { key: SectionKey; label: string; fields: { key: string; label: string }[] }[] = [
  {
    key: "subjective",
    label: "Subjective",
    fields: [
      { key: "presenting_complaint", label: "Presenting complaint" },
      { key: "history", label: "History" },
      { key: "medical_history_updates", label: "Medical history updates" },
    ],
  },
  {
    key: "objective",
    label: "Examination",
    fields: [
      { key: "extraoral", label: "Extra-oral" },
      { key: "intraoral", label: "Intra-oral" },
      { key: "tooth_findings", label: "Tooth findings" },
    ],
  },
  { key: "assessment", label: "Assessment", fields: [{ key: "diagnoses", label: "Diagnoses" }] },
  {
    key: "treatment_provided",
    label: "Treatment provided",
    fields: [
      { key: "procedures", label: "Procedures" },
      { key: "local_anaesthetic", label: "Local anaesthetic" },
    ],
  },
  {
    key: "plan",
    label: "Plan",
    fields: [
      { key: "options_discussed", label: "Options discussed" },
      { key: "consent", label: "Consent" },
      { key: "treatment_plan", label: "Treatment plan" },
      { key: "advice_given", label: "Advice given" },
      { key: "next_visit", label: "Next visit" },
    ],
  },
];

export const NEEDS_CHECKING_LABEL = "Needs checking";

/** Speakers are numbered by automatic speaker separation. */
export function speakerName(utterance: { speaker: number }) {
  return `Speaker ${utterance.speaker + 1}`;
}

const TOOTH_FIELDS = new Set(["tooth_findings", "diagnoses", "procedures"]);

export function isToothField(field: string) {
  return TOOTH_FIELDS.has(field);
}

export const SURFACES = [
  { code: "M", label: "Mesial" },
  { code: "D", label: "Distal" },
  { code: "O", label: "Occlusal" },
  { code: "B", label: "Buccal" },
  { code: "L", label: "Lingual" },
  { code: "P", label: "Palatal" },
  { code: "I", label: "Incisal" },
];

function entryText(entry: NoteEntry) {
  const tooth = entry.tooth ? `${entry.tooth}${entry.surfaces?.length ? ` ${entry.surfaces.join("")}` : ""}: ` : "";
  return `${tooth}${entry.text}`;
}

export type NoteOutline = { title: string; fields: { label: string; lines: string[] }[] }[];

/**
 * The finished note as sections, fields and lines, with empty fields left out. The full-note view,
 * "Copy as text" and the Word download all use this, so they always match. Items still marked for
 * checking are left out.
 */
export function noteOutline(note: ScribeNote): NoteOutline {
  const outline: NoteOutline = [];
  for (const section of NOTE_SECTIONS) {
    const fields: NoteOutline[number]["fields"] = [];
    for (const field of section.fields) {
      const entries = (note[section.key] as Record<string, NoteEntry[]>)[field.key] ?? [];
      const lines = entries.map(entryText).filter((line) => line.trim() !== "");
      if (lines.length > 0) fields.push({ label: field.label, lines });
    }
    if (fields.length > 0) outline.push({ title: section.label, fields });
  }
  return outline;
}

/** Plain text for pasting into practice management software. */
export function noteAsText(note: ScribeNote) {
  return noteOutline(note)
    .map((section) =>
      [section.title.toUpperCase(), ...section.fields.flatMap((field) => [`${field.label}:`, ...field.lines.map((line) => `- ${line}`)])].join("\n"),
    )
    .join("\n\n");
}
