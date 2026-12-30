package com.trackermaster.core.data.backup

import java.io.*
import java.security.SecureRandom
import java.nio.ByteBuffer
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.*

/** Each authenticated frame binds its sequence, size and file header. A final empty frame is mandatory. */
object SealedBackup {
    private const val BLOCK=65536
    private val magic="TMBAK001".toByteArray()
    fun transform(input:InputStream, output:OutputStream, password:String, encrypt:Boolean) {
        require(password.length in 12..256)
        val src=DataInputStream(input.buffered())
        val dst=DataOutputStream(output.buffered())
        val header=ByteArray(24)
        if(encrypt) {
            SecureRandom().nextBytes(header)
            magic.copyInto(header)
            dst.write(header)
        } else {
            src.readFully(header)
            require(header.copyOf(8).contentEquals(magic))
        }
        val spec=PBEKeySpec(password.toCharArray(),header.copyOfRange(8,24),600000,256)
        val key=try {
            SecretKeySpec(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded,"AES")
        } finally { spec.clearPassword() }
        val buffer=ByteArray(BLOCK+16)
        var frame=0L
        var total=0L
        val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        while(true) {
            val size=if(encrypt) src.read(buffer,0,BLOCK).coerceAtLeast(0) else src.readInt()
            require(size in 0..BLOCK && frame<100000)
            total+=size
            require(total<=1200L*1024*1024)
            val nonce=ByteBuffer.allocate(12).putLong(frame++).putInt(size).array()
            cipher.init(if(encrypt) Cipher.ENCRYPT_MODE else Cipher.DECRYPT_MODE,key,GCMParameterSpec(128,nonce))
            cipher.updateAAD(header)
            if(encrypt) dst.writeInt(size) else src.readFully(buffer,0,size+16)
            dst.write(cipher.doFinal(buffer,0,if(encrypt) size else size+16))
            if(size==0) break
        }
        require(src.read()==-1)
        dst.flush()
    }
}
