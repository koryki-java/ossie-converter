package ai.koryki.ossie.converter;

/** A finding of the validator: where, and what. */
public record Issue(Severity severity, String path, String message) {

    public enum Severity {
        ERROR,
        WARNING
    }

    @Override
    public String toString() {
        return severity + " " + path + ": " + message;
    }
}
