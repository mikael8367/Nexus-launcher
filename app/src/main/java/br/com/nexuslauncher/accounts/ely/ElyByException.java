package br.com.nexuslauncher.accounts.ely;

/** Safe, user-facing failure from the Ely.by authentication backend. Never contains credentials. */
public final class ElyByException extends Exception {
    public enum Kind { NETWORK, AUTHENTICATION, PROTOCOL }
    private final Kind kind;
    private final int httpStatus;
    private final String serverErrorCode;

    ElyByException(Kind kind, String message, int httpStatus, String serverErrorCode, Throwable cause) {
        super(message, cause);
        this.kind = kind;
        this.httpStatus = httpStatus;
        this.serverErrorCode = serverErrorCode;
    }
    public Kind getKind() { return kind; }
    public int getHttpStatus() { return httpStatus; }
    /** Ely.by's machine error identifier, if present; do not treat it as display text. */
    public String getServerErrorCode() { return serverErrorCode; }
}
