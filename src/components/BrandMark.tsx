export default function BrandMark({ small = false }: { small?: boolean }) {
  return (
    <span className={`brand-mark${small ? " brand-mark-small" : ""}`} aria-hidden="true">
      <svg viewBox="0 0 32 32" fill="none" aria-hidden="true">
        {small ? null : <rect width="32" height="32" rx="10" fill="currentColor" />}
        <path
          d="M5.5 15.5 16 6l10.5 9.5M8.5 13.5v12h15v-12"
          stroke={small ? "currentColor" : "#fff"}
          strokeWidth="2.4"
          strokeLinecap="round"
          strokeLinejoin="round"
        />
        <path
          d="M12.5 25.5v-7.2h7v7.2"
          stroke={small ? "currentColor" : "#fff"}
          strokeWidth="2.4"
          strokeLinecap="round"
          strokeLinejoin="round"
        />
      </svg>
    </span>
  );
}
