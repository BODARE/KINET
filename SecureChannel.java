package app.kinet.test;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Locale;

import javax.crypto.Cipher;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Encrypted messages between phones.
 *
 * Every message is sealed with AES-GCM using a key made from the session code.
 * The code is never sent over the network, so a phone that does not know the
 * code can neither join a session nor read the screen pictures.
 */
final class SecureChannel {

    static final int PORT = 47800;

    static final byte HELLO = 1;
    static final byte FRAME = 2;
    static final byte POINTER = 3;

    private static final int MAX_MESSAGE = 4 * 1024 * 1024;
    private static final int IV_LENGTH = 12;
    private static final int TAG_BITS = 128;
    private static final String CODE_LETTERS = "ABCDEFGHJKMNPQRSTUVWXYZ23456789";
    private static final SecureRandom RANDOM = new SecureRandom();

    static final class Message {
        final byte type;
        final byte[] body;

        Message(byte type, byte[] body) {
            this.type = type;
            this.body = body;
        }
    }

    /**
     * Holds the key for one session. The sharing phone makes ONE Sealer and uses it to
     * lock each screen picture once, then sends the same locked bytes to every viewer.
     */
    static final class Sealer {
        private final SecretKeySpec key;

        Sealer(String code) throws IOException {
            this.key = deriveKey(code);
        }

        /** Returns the complete message, ready to write to a socket. */
        byte[] seal(byte type, byte[] body) throws IOException {
            byte[] iv = new byte[IV_LENGTH];
            RANDOM.nextBytes(iv);
            byte[] sealed;
            try {
                Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
                cipher.updateAAD(new byte[]{type});
                sealed = cipher.doFinal(body);
            } catch (Exception e) {
                throw new IOException("Encryption failed", e);
            }
            ByteArrayOutputStream wire = new ByteArrayOutputStream(4 + 1 + IV_LENGTH + sealed.length);
            DataOutputStream d = new DataOutputStream(wire);
            d.writeInt(1 + IV_LENGTH + sealed.length);
            d.writeByte(type);
            d.write(iv);
            d.write(sealed);
            d.flush();
            return wire.toByteArray();
        }

        Message open(byte type, byte[] iv, byte[] sealed) throws IOException {
            try {
                Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
                cipher.updateAAD(new byte[]{type});
                return new Message(type, cipher.doFinal(sealed));
            } catch (Exception e) {
                throw new WrongCodeException();
            }
        }
    }

    private final Sealer sealer;
    private final DataInputStream in;
    private final DataOutputStream out;

    SecureChannel(InputStream in, OutputStream out, String code) throws IOException {
        this(in, out, new Sealer(code));
    }

    SecureChannel(InputStream in, OutputStream out, Sealer sealer) {
        this.sealer = sealer;
        this.in = new DataInputStream(new BufferedInputStream(in));
        this.out = new DataOutputStream(new BufferedOutputStream(out, 64 * 1024));
    }

    /** A fresh 10-character code such as "K7PQM-4XWRT" for every sharing session. */
    static String newCode() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 10; i++) {
            if (i == 5) sb.append('-');
            sb.append(CODE_LETTERS.charAt(RANDOM.nextInt(CODE_LETTERS.length())));
        }
        return sb.toString();
    }

    static String normalize(String code) {
        if (code == null) return "";
        return code.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", "");
    }

    private static SecretKeySpec deriveKey(String code) throws IOException {
        try {
            PBEKeySpec spec = new PBEKeySpec(
                    normalize(code).toCharArray(),
                    "kinet-test-v1".getBytes(StandardCharsets.UTF_8),
                    20000,
                    128);
            byte[] raw = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1")
                    .generateSecret(spec)
                    .getEncoded();
            return new SecretKeySpec(raw, "AES");
        } catch (Exception e) {
            throw new IOException("Could not prepare encryption", e);
        }
    }

    void send(byte type, byte[] body) throws IOException {
        sendSealed(sealer.seal(type, body));
    }

    /** Writes a message that was already sealed with {@link Sealer#seal}. */
    synchronized void sendSealed(byte[] wire) throws IOException {
        out.write(wire);
        out.flush();
    }

    Message receive() throws IOException {
        int length = in.readInt();
        if (length < 1 + IV_LENGTH + 16 || length > MAX_MESSAGE) {
            throw new IOException("Unexpected data");
        }
        byte type = in.readByte();
        byte[] iv = new byte[IV_LENGTH];
        in.readFully(iv);
        byte[] sealed = new byte[length - 1 - IV_LENGTH];
        in.readFully(sealed);
        return sealer.open(type, iv, sealed);
    }

    /** Thrown when a message cannot be opened, which almost always means the code was wrong. */
    static final class WrongCodeException extends IOException {
        private static final long serialVersionUID = 1L;

        WrongCodeException() {
            super("Wrong session code");
        }
    }
}
