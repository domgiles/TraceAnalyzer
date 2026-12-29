package com.dom.traceanalyzer.kernel;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** Works out a SQL ID from the text, so statements from 10g traces (which only have a hash value) get one too. */
final class SqlId {
    private static final String DIGITS = "0123456789abcdfghjkmnpqrstuvwxyz";

    private SqlId() { }

    /** The SQL ID, or null if the text doesn't produce this hash value, as when the trace holds altered or cut-off text. */
    static String of(byte[] text, int length, long hash) {
        try {
            MessageDigest md5 = MessageDigest.getInstance("MD5");
            md5.update(text, 0, length);
            md5.update((byte) 0);
            byte[] digest = md5.digest();
            long high = word(digest, 8), low = word(digest, 12);
            if (low != hash) return null;
            long value = high << 32 | low;
            char[] id = new char[13];
            for (int i = 12; i >= 0; i--) {
                id[i] = DIGITS.charAt((int) (value & 31));
                value >>>= 5;
            }
            return new String(id);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static long word(byte[] b, int at) {
        return (b[at] & 0xFFL) | (b[at + 1] & 0xFFL) << 8 | (b[at + 2] & 0xFFL) << 16 | (b[at + 3] & 0xFFL) << 24;
    }
}
