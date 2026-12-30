package com.trackermaster.core.data.backup

import org.junit.Test
import org.junit.Assert.*
import java.io.*

class SealedBackupTest {
    private fun convert(bytes:ByteArray,encode:Boolean,pw:String="test only 12345"):ByteArray {
        val out=ByteArrayOutputStream()
        SealedBackup.transform(bytes.inputStream(),out,pw,encode)
        return out.toByteArray()
    }

    @Test fun framesAndAuthentication() {
        val bytes=ByteArray(132000){ it.toByte() }
        val sealed=convert(bytes,true)
        assertArrayEquals(bytes,convert(sealed,false))
        assertTrue(runCatching { convert(sealed,false,"not the right key") }.isFailure)
        assertTrue(runCatching { convert(sealed.copyOf(sealed.size-20),false) }.isFailure)
        sealed[100]=(sealed[100].toInt() xor 1).toByte()
        assertTrue(runCatching { convert(sealed,false) }.isFailure)
    }
}
