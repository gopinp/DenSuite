import type { Paragraph as ParagraphType } from "docx";
import { type ScribeNote, noteOutline } from "./scribe-note";

export type WordNoteDetails = {
  /** When the appointment was recorded (ISO timestamp). */
  recordedAt: string;
  /** Set once the dentist has approved the note (ISO timestamp). */
  approvedAt: string | null;
  /** Spoken language of the appointment, e.g. "Polish". Omitted for English. */
  spokenLanguage?: string;
};

function formatDate(value: string) {
  return new Date(value).toLocaleString("en-GB", { dateStyle: "long", timeStyle: "short" });
}

/** Builds the note as a Word document in the browser and downloads it. Nothing is sent to a server. */
export async function downloadNoteAsWord(note: ScribeNote, details: WordNoteDetails) {
  // Loaded on demand so the library is only fetched when someone downloads a note.
  const { Document, HeadingLevel, Packer, Paragraph, TextRun } = await import("docx");

  const header: ParagraphType[] = [
    new Paragraph({ text: "Clinical note", heading: HeadingLevel.TITLE }),
    new Paragraph({ children: [new TextRun({ text: `Appointment recorded ${formatDate(details.recordedAt)}`, color: "475569" })] }),
  ];
  if (details.spokenLanguage) {
    header.push(
      new Paragraph({
        children: [new TextRun({ text: `Appointment conducted in ${details.spokenLanguage}; note written in English.`, color: "475569" })],
      }),
    );
  }
  header.push(
    new Paragraph({
      spacing: { after: 240 },
      children: [
        details.approvedAt
          ? new TextRun({ text: `Approved by the dentist ${formatDate(details.approvedAt)}`, color: "475569" })
          : new TextRun({ text: "DRAFT: not yet approved by the dentist", bold: true, color: "B91C1C" }),
      ],
    }),
  );

  const body: ParagraphType[] = [];
  const outline = noteOutline(note);
  for (const section of outline) {
    body.push(new Paragraph({ text: section.title, heading: HeadingLevel.HEADING_1 }));
    for (const field of section.fields) {
      body.push(new Paragraph({ text: field.label, heading: HeadingLevel.HEADING_2 }));
      for (const line of field.lines) body.push(new Paragraph({ text: line, bullet: { level: 0 } }));
    }
  }
  if (outline.length === 0) {
    body.push(new Paragraph({ text: "No clinical content was recorded in this note." }));
  }

  const document = new Document({
    creator: "Den Scribe",
    title: "Clinical note",
    sections: [{ children: [...header, ...body] }],
  });
  const blob = await Packer.toBlob(document);
  const url = URL.createObjectURL(blob);
  const link = window.document.createElement("a");
  link.href = url;
  link.download = `clinical-note-${details.recordedAt.slice(0, 10)}${details.approvedAt ? "" : "-draft"}.docx`;
  window.document.body.append(link);
  link.click();
  link.remove();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
}
