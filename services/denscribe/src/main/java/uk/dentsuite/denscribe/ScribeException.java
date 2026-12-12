package uk.dentsuite.denscribe;

/**
 * A processing failure whose message is safe to show the dentist. It never contains clinical content;
 * provider responses and stack traces go to the log only.
 */
public class ScribeException extends RuntimeException {
    public ScribeException(String userMessage) {
        super(userMessage);
    }

    public ScribeException(String userMessage, Throwable cause) {
        super(userMessage, cause);
    }
}
