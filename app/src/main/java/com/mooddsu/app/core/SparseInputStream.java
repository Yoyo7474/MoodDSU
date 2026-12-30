/*
 * Copyright (C) 2019 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.mooddsu.app.core;

import static java.lang.Math.min;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.Locale;

/**
 * Detects Android sparse image headers and unsparses on the fly when streaming into gsid.
 */
public class SparseInputStream extends InputStream {
    static final int FILE_HDR_SIZE = 28;
    static final int CHUNK_HDR_SIZE = 12;

    private static class SparseChunk {
        static final short RAW = (short) 0xCAC1;
        static final short FILL = (short) 0xCAC2;
        static final short DONTCARE = (short) 0xCAC3;
        short mChunkType;
        int mChunkSize;
        int mTotalSize;
        byte[] fill;

        @Override
        public String toString() {
            return String.format(
                    Locale.getDefault(),
                    "type: %x, chunk_size: %d, total_size: %d",
                    mChunkType, mChunkSize, mTotalSize
            );
        }
    }

    private final BufferedInputStream mIn;
    private final boolean mIsSparse;
    private long mBlockSize;
    private long mTotalBlocks;
    private long mTotalChunks;
    private SparseChunk mCur;
    private long mLeft;
    private int mCurChunks;

    public SparseInputStream(BufferedInputStream in) throws IOException {
        mIn = in;
        in.mark(FILE_HDR_SIZE * 2);
        byte[] header = new byte[FILE_HDR_SIZE];
        int readTotal = 0;
        while (readTotal < FILE_HDR_SIZE) {
            int n = mIn.read(header, readTotal, FILE_HDR_SIZE - readTotal);
            if (n < 0) break;
            readTotal += n;
        }
        if (readTotal < FILE_HDR_SIZE) {
            mIsSparse = false;
            mIn.reset();
            return;
        }
        ByteBuffer buf = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN);
        mIsSparse = (buf.getInt() == 0xed26ff3a);
        if (!mIsSparse) {
            mIn.reset();
            return;
        }
        int major = buf.getShort();
        if (major > 0x1) {
            throw new IOException("Unsupported sparse version: " + major);
        }
        buf.getShort(); // minor
        if (buf.getShort() != FILE_HDR_SIZE) {
            throw new IOException("Illegal sparse file header size");
        }
        if (buf.getShort() != CHUNK_HDR_SIZE) {
            throw new IOException("Illegal sparse chunk header size");
        }
        mBlockSize = Integer.toUnsignedLong(buf.getInt());
        if ((mBlockSize & 0x3) != 0) {
            throw new IOException("Illegal sparse block size: " + mBlockSize);
        }
        mTotalBlocks = Integer.toUnsignedLong(buf.getInt());
        mTotalChunks = Integer.toUnsignedLong(buf.getInt());
        mLeft = 0;
        mCurChunks = 0;
    }

    private byte[] readFull(InputStream in, int size) throws IOException {
        byte[] buf = new byte[size];
        for (int done = 0; done < size; ) {
            int n = in.read(buf, done, size - done);
            if (n < 0) throw new IOException("Unexpected EOF while reading sparse chunk");
            done += n;
        }
        return buf;
    }

    private SparseChunk readChunk() throws IOException {
        ByteBuffer buf = ByteBuffer.wrap(readFull(mIn, CHUNK_HDR_SIZE)).order(ByteOrder.LITTLE_ENDIAN);
        SparseChunk chunk = new SparseChunk();
        chunk.mChunkType = buf.getShort();
        buf.getShort(); // reserved
        chunk.mChunkSize = buf.getInt();
        chunk.mTotalSize = buf.getInt();
        return chunk;
    }

    private boolean prepareChunk() throws IOException {
        if (mCur == null || mLeft <= 0) {
            if (++mCurChunks > mTotalChunks) return true;
            mCur = readChunk();
            if (mCur.mChunkType == SparseChunk.FILL) {
                mCur.fill = readFull(mIn, 4);
            }
            mLeft = Integer.toUnsignedLong(mCur.mChunkSize) * mBlockSize;
        }
        return mLeft == 0;
    }

    @Override
    public int read(byte[] buf, int off, int len) throws IOException {
        if (!mIsSparse) return mIn.read(buf, off, len);
        if (prepareChunk()) return -1;
        int n;
        switch (mCur.mChunkType) {
            case SparseChunk.RAW:
                n = mIn.read(buf, off, (int) min(mLeft, len));
                if (n > 0) mLeft -= n;
                return n;
            case SparseChunk.DONTCARE:
                n = (int) min(mLeft, len);
                Arrays.fill(buf, off, off + n, (byte) 0);
                mLeft -= n;
                return n;
            case SparseChunk.FILL:
                return super.read(buf, off, len);
            default:
                throw new IOException("Unsupported sparse chunk: " + mCur);
        }
    }

    @Override
    public int read() throws IOException {
        if (!mIsSparse) return mIn.read();
        if (prepareChunk()) return -1;
        int ret;
        switch (mCur.mChunkType) {
            case SparseChunk.RAW:
                ret = mIn.read();
                break;
            case SparseChunk.DONTCARE:
                ret = 0;
                break;
            case SparseChunk.FILL:
                ret = Byte.toUnsignedInt(mCur.fill[(4 - ((int) mLeft & 0x3)) & 0x3]);
                break;
            default:
                throw new IOException("Unsupported sparse chunk: " + mCur);
        }
        mLeft--;
        return ret;
    }

    public long getUnsparseSize() {
        return mIsSparse ? mBlockSize * mTotalBlocks : -1L;
    }
}
