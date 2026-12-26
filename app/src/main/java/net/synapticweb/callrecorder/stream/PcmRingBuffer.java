/*
 * Derivative work based on modifications of SW Call Recorder.
 * Original copyright (C) 2019 Eugen Rădulescu <synapticwebb@gmail.com> - All rights reserved.
 */

package net.synapticweb.callrecorder.stream;

/**
 * Thread-safe, bounded, non-blocking byte ring buffer for raw PCM audio.
 * On overrun, the oldest unread bytes are dropped so the AudioRecord producer
 * thread never blocks.
 */
public class PcmRingBuffer {
    private final byte[] buffer;
    private final int capacity;
    private int readPos = 0;
    private int writePos = 0;
    private int available = 0;
    private long droppedBytes = 0;

    public PcmRingBuffer(int capacityBytes) {
        if (capacityBytes <= 0) {
            throw new IllegalArgumentException("capacityBytes must be > 0");
        }
        this.capacity = capacityBytes;
        this.buffer = new byte[capacityBytes];
    }

    /**
     * Writes {@code length} bytes from {@code src[offset..offset+length)} without blocking.
     * If the buffer does not have enough free space, oldest unread bytes are overwritten/dropped.
     */
    public synchronized void write(byte[] src, int offset, int length) {
        if (src == null || length <= 0) {
            return;
        }
        if (offset < 0 || offset + length > src.length) {
            throw new IndexOutOfBoundsException("Invalid offset/length for source array");
        }

        // If a single write exceeds capacity, keep only its trailing capacity bytes.
        if (length >= capacity) {
            int start = offset + (length - capacity);
            int overflow = available + (length - capacity);
            droppedBytes += overflow;
            System.arraycopy(src, start, buffer, 0, capacity);
            readPos = 0;
            writePos = 0;
            available = capacity;
            notifyAll();
            return;
        }

        int free = capacity - available;
        if (length > free) {
            int toDrop = length - free;
            readPos = (readPos + toDrop) % capacity;
            available -= toDrop;
            droppedBytes += toDrop;
        }

        int firstPart = Math.min(length, capacity - writePos);
        System.arraycopy(src, offset, buffer, writePos, firstPart);
        int secondPart = length - firstPart;
        if (secondPart > 0) {
            System.arraycopy(src, offset + firstPart, buffer, 0, secondPart);
        }
        writePos = (writePos + length) % capacity;
        available += length;
        notifyAll();
    }

    /**
     * Reads up to {@code maxLength} bytes into {@code dst}. Returns the number of bytes read,
     * or 0 if the buffer is currently empty.
     */
    public synchronized int read(byte[] dst, int offset, int maxLength) {
        if (dst == null || maxLength <= 0 || available == 0) {
            return 0;
        }
        int toRead = Math.min(maxLength, available);
        int firstPart = Math.min(toRead, capacity - readPos);
        System.arraycopy(buffer, readPos, dst, offset, firstPart);
        int secondPart = toRead - firstPart;
        if (secondPart > 0) {
            System.arraycopy(buffer, 0, dst, offset + firstPart, secondPart);
        }
        readPos = (readPos + toRead) % capacity;
        available -= toRead;
        return toRead;
    }

    /**
     * Waits up to {@code timeoutMs} milliseconds for data to become available, then reads.
     */
    public synchronized int readBlocking(byte[] dst, int offset, int maxLength, long timeoutMs)
            throws InterruptedException {
        if (available == 0 && timeoutMs > 0) {
            wait(timeoutMs);
        }
        return read(dst, offset, maxLength);
    }

    public synchronized int available() {
        return available;
    }

    public synchronized long getDroppedBytes() {
        return droppedBytes;
    }

    public synchronized void clear() {
        readPos = 0;
        writePos = 0;
        available = 0;
    }
}
