/*
 * © 2016-present FlowCrypt a.s. Limitations apply. Contact human@flowcrypt.com
 * Contributors: Ivan Pizhenko
 *               DenBond7
 */

package com.flowcrypt.email.api.retrofit.response.model

import android.os.Parcel
import com.flowcrypt.email.core.msg.RawBlockParser
import com.flowcrypt.email.extensions.kotlin.asContentTypeOrNull
import com.flowcrypt.email.security.pgp.PgpKey
import jakarta.mail.internet.MimePart
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets

object MsgBlockFactory {
  val supportedMsgBlockTypes = listOf(
    MsgBlock.Type.PUBLIC_KEY,
    MsgBlock.Type.DECRYPT_ERROR,
    MsgBlock.Type.DECRYPTED_ATT,
    MsgBlock.Type.ENCRYPTED_ATT
  )

  fun fromParcel(type: MsgBlock.Type, source: Parcel): MsgBlock {
    return when (type) {
      MsgBlock.Type.PUBLIC_KEY -> PublicKeyMsgBlock(source)
      MsgBlock.Type.DECRYPT_ERROR -> DecryptErrorMsgBlock(source)
      MsgBlock.Type.DECRYPTED_ATT -> DecryptedAttMsgBlock(source)
      MsgBlock.Type.ENCRYPTED_ATT -> EncryptedAttMsgBlock(source)
      MsgBlock.Type.SIGNED_CONTENT -> SignedMsgBlock(source)
      MsgBlock.Type.SECURITY_WARNING -> SecurityWarningMsgBlock(source)
      else -> GenericMsgBlock(type, source)
    }
  }

  fun fromContent(
    type: MsgBlock.Type,
    content: String?,
    signature: String? = null,
    isOpenPGPMimeSigned: Boolean
  ): MsgBlock {
    return when (type) {
      MsgBlock.Type.PUBLIC_KEY -> if (content.isNullOrEmpty()) {
        PublicKeyMsgBlock(
          content = content,
          keyDetails = null,
          error = MsgBlockError("empty source"),
          isOpenPGPMimeSigned = isOpenPGPMimeSigned
        )
      } else {
        try {
          val keyDetails = PgpKey.parseKeys(source = content).pgpKeyDetailsList.firstOrNull()
          PublicKeyMsgBlock(
            content = content,
            keyDetails = keyDetails,
            isOpenPGPMimeSigned = isOpenPGPMimeSigned
          )
        } catch (e: Exception) {
          e.printStackTrace()
          PublicKeyMsgBlock(
            content = content,
            keyDetails = null,
            error = MsgBlockError("[" + e.javaClass.simpleName + "]: " + e.message),
            isOpenPGPMimeSigned = isOpenPGPMimeSigned
          )
        }
      }

      MsgBlock.Type.DECRYPT_ERROR -> DecryptErrorMsgBlock(
        content = content,
        decryptErr = null,
        isOpenPGPMimeSigned = isOpenPGPMimeSigned
      )

      MsgBlock.Type.SIGNED_CONTENT -> SignedMsgBlock(
        content = content,
        signature = signature,
        isOpenPGPMimeSigned = isOpenPGPMimeSigned
      )

      else -> GenericMsgBlock(
        type = type,
        content = content,
        isOpenPGPMimeSigned = isOpenPGPMimeSigned
      )
    }
  }

  fun fromAttachment(
    type: MsgBlock.Type,
    rawBlock: RawBlockParser.RawBlock,
    mimePart: MimePart,
    isOpenPGPMimeSigned: Boolean
  ): MsgBlock {
    try {
      val data = rawBlock.content
      val attMeta = AttMeta(
        name = mimePart.fileName,
        data = data,
        length = data.size.toLong(),
        type = mimePart.contentType,
        contentId = mimePart.contentID
      )
      val content = if (mimePart.isMimeType("text/*")) {
        val charset = mimePart.contentType.asContentTypeOrNull()
          ?.parameterList?.get("charset")
          ?.let { runCatching { Charset.forName(it) }.getOrNull() }
          ?: StandardCharsets.UTF_8
        String(data, charset)
      } else null
      return when (type) {
        MsgBlock.Type.DECRYPTED_ATT -> DecryptedAttMsgBlock(
          content = null,
          attMeta = attMeta,
          decryptErr = null,
          isOpenPGPMimeSigned = isOpenPGPMimeSigned
        )

        MsgBlock.Type.ENCRYPTED_ATT -> EncryptedAttMsgBlock(
          content = content,
          attMeta = attMeta,
          isOpenPGPMimeSigned = isOpenPGPMimeSigned
        )

        MsgBlock.Type.PLAIN_ATT -> PlainAttMsgBlock(
          content = content,
          attMeta = attMeta,
          isOpenPGPMimeSigned = isOpenPGPMimeSigned
        )

        MsgBlock.Type.INLINE_ATT -> InlineAttMsgBlock(
          content = content,
          attMeta = attMeta,
          isOpenPGPMimeSigned = isOpenPGPMimeSigned
        )

        else ->
          throw IllegalArgumentException("Can't create block of type ${type.name} from attachment")
      }
    } catch (e: Exception) {
      e.printStackTrace()
      return GenericMsgBlock(
        type = type,
        content = null,
        error = MsgBlockError("[" + e.javaClass.simpleName + "]: " + e.message),
        isOpenPGPMimeSigned = isOpenPGPMimeSigned
      )
    }
  }
}
