package de.schliweb.sambalite.desktop.core;

import com.hierynomus.mserref.NtStatus;
import com.hierynomus.mssmb2.SMBApiException;
import com.hierynomus.protocol.transport.TransportException;
import com.hierynomus.smbj.common.SMBRuntimeException;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.NoSuchFileException;
import java.util.concurrent.TimeoutException;

/** What went wrong, in the few kinds the user can do something about. */
public enum Failure {
    /** User or password wrong, or the account may not log in. */
    LOGIN,
    /** The server is not found or does not answer. */
    UNREACHABLE,
    /** It took too long. */
    TIMEOUT,
    /** The share, folder or file is not there. */
    MISSING,
    /** Not allowed. */
    DENIED,
    /** The name is taken. */
    EXISTS,
    /** The server does not offer the encryption or signing the connection requires. */
    SECURITY,
    /** No room left on the server or on this computer. */
    FULL,
    /** A file is in use by somebody else. */
    BUSY,
    /** Stopped by the user. */
    CANCELLED,
    /** Anything else; the message says more. */
    OTHER;

    /** The kind of a failure, looking through what it was wrapped in. */
    public static Failure of(Throwable t) {
        for (Throwable e = t; e != null; e = e.getCause()) {
            Failure f = own(e);
            if (f != null) {
                return f;
            }
            if (e.getCause() == e) {
                break;
            }
        }
        return OTHER;
    }

    private static Failure own(Throwable e) {
        if (e instanceof Cancelled || e instanceof InterruptedIOException && !(e instanceof SocketTimeoutException)
                || e instanceof InterruptedException) {
            return CANCELLED;
        }
        if (e instanceof PasswordNeeded) {
            return LOGIN;
        }
        if (e instanceof NoSuchFileException) {
            return MISSING;
        }
        if (e instanceof AccessDeniedException) {
            return DENIED;
        }
        if (e instanceof FileAlreadyExistsException) {
            return EXISTS;
        }
        if (e instanceof UnknownHostException || e instanceof ConnectException
                || e instanceof NoRouteToHostException) {
            return UNREACHABLE;
        }
        if (e instanceof SocketTimeoutException || e instanceof TimeoutException) {
            return TIMEOUT;
        }
        if (e instanceof SMBApiException api) {
            return switch ((int) api.getStatusCode()) {
                // wrong password, no such user, restricted, expired, locked out, must change, hours,
                // workstation: SMBJ knows them only as STATUS_OTHER
                case 0xC000006A, 0xC0000064, 0xC000006E, 0xC0000193, 0xC0000234, 0xC0000224,
                        0xC000006F, 0xC0000070 -> LOGIN;
                case 0xC00000A2, 0xC00000CA -> DENIED; // write protected, network access denied
                case 0xC0000044 -> FULL; // quota exceeded
                default -> status(api.getStatus());
            };
        }
        String message = String.valueOf(e.getMessage());
        if (message.contains("No space left") || message.contains("not enough space")) {
            return FULL;
        }
        if (e instanceof SMBRuntimeException && (message.contains("encrypt") || message.contains("sign"))
                && !(e.getCause() instanceof TransportException)) {
            return SECURITY;
        }
        return null;
    }

    private static Failure status(NtStatus s) {
        if (missing(s)) {
            return MISSING;
        }
        return switch (s) {
            case STATUS_LOGON_FAILURE, STATUS_ACCOUNT_DISABLED, STATUS_PASSWORD_EXPIRED,
                    STATUS_LOGON_TYPE_NOT_GRANTED -> LOGIN;
            case STATUS_ACCESS_DENIED, STATUS_CANNOT_DELETE, STATUS_PRIVILEGE_NOT_HELD -> DENIED;
            case STATUS_OBJECT_NAME_COLLISION, STATUS_FILE_IS_A_DIRECTORY -> EXISTS;
            case STATUS_DISK_FULL -> FULL;
            case STATUS_BAD_NETWORK_PATH -> UNREACHABLE;
            case STATUS_SHARING_VIOLATION, STATUS_FILE_LOCK_CONFLICT, STATUS_LOCK_NOT_GRANTED,
                    STATUS_DELETE_PENDING -> BUSY;
            case STATUS_IO_TIMEOUT -> TIMEOUT;
            case STATUS_NOT_SUPPORTED -> SECURITY;
            default -> OTHER;
        };
    }

    /** Whether a status means: not there. */
    public static boolean missing(NtStatus s) {
        return s == NtStatus.STATUS_OBJECT_NAME_NOT_FOUND || s == NtStatus.STATUS_OBJECT_PATH_NOT_FOUND
                || s == NtStatus.STATUS_NO_SUCH_FILE || s == NtStatus.STATUS_BAD_NETWORK_NAME
                || s == NtStatus.STATUS_NOT_FOUND || s == NtStatus.STATUS_OBJECT_NAME_INVALID;
    }

    /** SMBJ's exceptions are unchecked; the app's calls throw {@link IOException}s of the right kind. */
    static IOException io(Throwable e, String path) {
        if (e instanceof IOException io) {
            return io;
        }
        if (e instanceof SMBApiException api) {
            NtStatus s = api.getStatus();
            if (missing(s)) {
                return (IOException) new NoSuchFileException(path, null, s.name()).initCause(e);
            }
            if (s == NtStatus.STATUS_ACCESS_DENIED) {
                return (IOException) new AccessDeniedException(path, null, s.name()).initCause(e);
            }
            if (s == NtStatus.STATUS_OBJECT_NAME_COLLISION) {
                return (IOException) new FileAlreadyExistsException(path, null, s.name()).initCause(e);
            }
        }
        return new IOException(e.getMessage(), e);
    }

    /** Thrown where the user stopped something. */
    public static final class Cancelled extends InterruptedIOException {
        private static final long serialVersionUID = 1L;

        public Cancelled() {
            super("Cancelled");
        }
    }

    /** There is no password for a connection that needs one. */
    public static final class PasswordNeeded extends IOException {
        private static final long serialVersionUID = 1L;

        public PasswordNeeded(String connection) {
            super("No password for " + connection);
        }
    }
}
