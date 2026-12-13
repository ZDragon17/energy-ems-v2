package com.energy.common.observability.logdiag;

import java.io.BufferedReader;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/** 限制实际读取的字节数与单行内存；不使用会先构造完整超长行的 readLine()。 */
final class LogScanReader implements AutoCloseable {
    static final class Budget {
        private final long maximum;
        long bytes;
        boolean exhausted;

        Budget(long maximum) { this.maximum = maximum; }
        long remaining() { return maximum - bytes; }
    }

    record Line(String text, boolean clipped) {}

    private final BufferedReader reader;
    private final int maxChars;

    LogScanReader(InputStream source, long snapshotSize, Budget budget, int maxChars) {
        this.maxChars = maxChars;
        this.reader = new BufferedReader(new InputStreamReader(new FilterInputStream(source) {
            private long fileRemaining = snapshotSize;

            @Override
            public int read() throws IOException {
                byte[] single = new byte[1];
                return read(single, 0, 1) < 0 ? -1 : single[0] & 0xff;
            }

            @Override
            public int read(byte[] target, int offset, int length) throws IOException {
                if (length == 0) return 0;
                if (fileRemaining == 0) return -1;
                if (budget.remaining() == 0) {
                    budget.exhausted = true;
                    return -1;
                }
                int allowed = (int) Math.min(length, Math.min(fileRemaining, budget.remaining()));
                int count = in.read(target, offset, allowed);
                if (count < 0) { fileRemaining = 0; return -1; }
                budget.bytes += count;
                fileRemaining -= count;
                return count;
            }
        }, StandardCharsets.UTF_8), 4096);
    }

    Line nextLine() throws IOException {
        StringBuilder line = new StringBuilder(Math.min(maxChars, 256));
        boolean clipped = false;
        boolean seen = false;
        int ch;
        while ((ch = reader.read()) >= 0) {
            seen = true;
            if (ch == '\n') break;
            if (line.length() < maxChars) line.append((char) ch);
            else clipped = true;
        }
        if (!seen) return null;
        if (!line.isEmpty() && line.charAt(line.length() - 1) == '\r') {
            line.setLength(line.length() - 1);
        }
        return new Line(line.toString(), clipped);
    }

    @Override
    public void close() throws IOException { reader.close(); }
}
