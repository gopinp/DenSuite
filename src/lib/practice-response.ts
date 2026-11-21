export async function readPracticeResponse<T>(response: Response): Promise<T> {
  const contentType = response.headers.get("content-type") ?? "";
  if (!contentType.toLowerCase().includes("application/json")) {
    console.error("Practice service returned a non-JSON response.", {
      status: response.status,
      contentType,
      url: response.url,
    });
    throw new Error(
      `Practice details could not be loaded: the service returned an unexpected response (HTTP ${response.status}). Please retry or contact support.`,
    );
  }
  let result: unknown;
  try {
    result = await response.json();
  } catch (error) {
    console.error("Practice service returned invalid JSON.", error);
    throw new Error("Practice details could not be loaded: the service returned invalid data. Please retry or contact support.");
  }
  if (!response.ok) {
    const message = typeof result === "object" && result !== null && "message" in result
      && typeof result.message === "string" ? result.message : null;
    throw new Error(message ?? `Practice details could not be loaded (HTTP ${response.status}).`);
  }
  if (typeof result !== "object" || result === null || !("practices" in result)
      || !Array.isArray(result.practices) || !("practiceSetup" in result)
      || (result.practiceSetup !== "SINGLE" && result.practiceSetup !== "MULTIPLE")) {
    console.error("Practice service returned an invalid practice list.");
    throw new Error("Practice details could not be loaded: the service returned invalid data. Please retry or contact support.");
  }
  return result as T;
}
