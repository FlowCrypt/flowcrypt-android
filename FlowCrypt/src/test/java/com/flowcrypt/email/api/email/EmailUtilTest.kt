/*
 * © 2016-present FlowCrypt a.s. Limitations apply. Contact human@flowcrypt.com
 * Contributors: denbond7
 */

package com.flowcrypt.email.api.email

import com.flowcrypt.email.api.email.model.AttachmentInfo
import com.flowcrypt.email.api.email.model.IncomingMessageInfo
import com.flowcrypt.email.api.email.model.LocalFolder
import com.flowcrypt.email.api.email.model.OutgoingMessageInfo
import com.flowcrypt.email.api.retrofit.response.model.VerificationResult
import com.flowcrypt.email.database.entity.AccountEntity
import com.flowcrypt.email.database.entity.MessageEntity
import com.flowcrypt.email.model.MessageEncryptionType
import com.flowcrypt.email.model.MessageType
import jakarta.mail.Message
import jakarta.mail.Multipart
import jakarta.mail.Session
import jakarta.mail.internet.InternetAddress
import jakarta.mail.internet.MimeMessage
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Properties

/**
 * @author Denys Bondarenko
 */
class EmailUtilTest {
  @Test
  fun testGetGmailBackupSearchQuery() {
    val email = "junit@example.com"
    val expectedString = """from:${email} to:${email}""" +
        """ (subject:"Your FlowCrypt Backup" """ +
        """OR subject: "Your CryptUp Backup" """ +
        """OR subject: "All you need to know about CryptUP (contains a backup)" """ +
        """OR subject: "CryptUP Account Backup") -is:spam -is:trash"""
    val gotString = EmailUtil.getGmailBackupSearchQuery(email)
    assertEquals(expectedString, gotString)
  }

  @Test
  fun testGenNewMessagePlain() {
    val accountEntity = AccountEntity("junit@example.com")
    val subject = "subject"
    val msg = "Some plain message"
    val fromRecipients = listOf(InternetAddress(accountEntity.email))
    val toRecipients = listOf(InternetAddress("toRecipient@example.com"))
    val ccRecipients = listOf(InternetAddress("ccRecipient@example.com"))
    val bccRecipients = listOf(InternetAddress("bccRecipient@example.com"))

    val outgoingMessageInfo = OutgoingMessageInfo(
      account = accountEntity.email,
      subject = subject,
      msg = msg,
      toRecipients = toRecipients,
      ccRecipients = ccRecipients,
      bccRecipients = bccRecipients,
      from = InternetAddress(accountEntity.email),
      encryptionType = MessageEncryptionType.STANDARD,
      messageType = MessageType.NEW,
      uid = 1000
    )
    val newMsg = runBlocking {
      EmailUtil.prepareNewMsg(
        session = Session.getInstance(Properties()),
        info = outgoingMessageInfo
      )
    }
    newMsg.saveChanges()

    assertEquals(subject, newMsg.subject)
    assertEquals(msg, (newMsg.content as Multipart).getBodyPart(0).content)
    assertEquals(fromRecipients, newMsg.from.toList())
    assertEquals(toRecipients, newMsg.getRecipients(Message.RecipientType.TO).toList())
    assertEquals(ccRecipients, newMsg.getRecipients(Message.RecipientType.CC).toList())
    assertEquals(bccRecipients, newMsg.getRecipients(Message.RecipientType.BCC).toList())
    assertEquals(
      LocalDate.now(), newMsg.sentDate.toInstant()
        .atZone(ZoneId.systemDefault())
        .toLocalDate()
    )
    assertTrue(newMsg.getHeader("MIME-Version").first() == "1.0")
  }

  @Test
  fun testGenReplyMessagePlain() {
    val session = Session.getInstance(Properties())
    val replyToMIME = MimeMessage(
      session,
      ByteArrayInputStream(REPLY_TO_MIME_MESSAGE.toByteArray())
    )
    val replyToText = replyToMIME.content as String
    val accountEntity = AccountEntity("receiver@receiver.com")
    val receivedDate = Instant.now()
    val incomingMessageInfo = IncomingMessageInfo(
      msgEntity = MessageEntity(
        account = accountEntity.email,
        accountType = accountEntity.accountType,
        folder = "INBOX",
        uid = 123,
        fromAddresses = InternetAddress.toString(replyToMIME.from),
        receivedDate = receivedDate.toEpochMilli()
      ),
      localFolder = LocalFolder(
        account = accountEntity.email,
        fullName = JavaEmailConstants.FOLDER_INBOX
      ),
      text = replyToText,
      encryptionType = MessageEncryptionType.STANDARD,
      verificationResult = VerificationResult(
        hasEncryptedParts = false,
        hasSignedParts = false,
        hasMixedSignatures = false,
        isPartialSigned = false,
        keyIdOfSigningKeys = emptySet(),
        hasBadSignatures = false
      )
    )

    val replyText = "Reply text" + EmailUtil.genReplyContent(incomingMessageInfo)

    val outgoingMessageInfo = OutgoingMessageInfo(
      account = accountEntity.email,
      //need to clarify should we override subject or not. Currently we override
      subject = "subject that will be overridden",
      msg = replyText,
      toRecipients = replyToMIME.from.toList().map { it as InternetAddress },
      from = InternetAddress(accountEntity.email),
      encryptionType = MessageEncryptionType.STANDARD,
      messageType = MessageType.REPLY,
      uid = 1000
    )

    val replyMIME = EmailUtil.genReplyMessage(replyToMsg = replyToMIME, info = outgoingMessageInfo)
    replyMIME.saveChanges()

    assertEquals("Re: " + replyToMIME.subject, replyMIME.subject)
    assertEquals(
      replyToMIME.getRecipients(Message.RecipientType.TO).toList(),
      replyMIME.from.toList()
    )
    assertArrayEquals(replyToMIME.from, replyMIME.getRecipients(Message.RecipientType.TO))
    assertArrayEquals(
      replyToMIME.getHeader(JavaEmailConstants.HEADER_MESSAGE_ID),
      replyMIME.getHeader("In-Reply-To")
    )
    assertArrayEquals(
      replyToMIME.getHeader(JavaEmailConstants.HEADER_MESSAGE_ID),
      replyMIME.getHeader("References")
    )
  }


  @Test
  fun testGenReplyMessagePlainOmitsDecryptedQuoteFromEncryptedSource() {
    val session = Session.getInstance(Properties())
    val replyToMIME = MimeMessage(
      session,
      ByteArrayInputStream(REPLY_TO_MIME_MESSAGE.toByteArray())
    )
    val accountEntity = AccountEntity("receiver@receiver.com")
    val decryptedQuote = "Decrypted quoted content"
    val quotedText = "\n\nOn yesterday, sender wrote:\n> $decryptedQuote"
    val outgoingMessageInfo = OutgoingMessageInfo(
      account = accountEntity.email,
      subject = "subject",
      msg = "Reply text",
      quotedTextForReply = quotedText,
      hasDecryptedSourceContent = true,
      toRecipients = replyToMIME.from.toList().map { it as InternetAddress },
      from = InternetAddress(accountEntity.email),
      encryptionType = MessageEncryptionType.STANDARD,
      messageType = MessageType.REPLY,
      uid = 1000
    )

    val replyMIME = EmailUtil.genReplyMessage(replyToMsg = replyToMIME, info = outgoingMessageInfo)
    replyMIME.saveChanges()
    val body = (replyMIME.content as Multipart).getBodyPart(0).content as String
    assertEquals("Reply text", body)
    assertTrue(!body.contains(decryptedQuote))
  }

  @Test
  fun testPrepareNewMsgPlainOmitsDecryptedSourceTextFromEncryptedSource() {
    val accountEntity = AccountEntity("junit@example.com")
    val decryptedSourceText = "\n\n---------- Forwarded message ---------\nDecrypted source"
    val outgoingMessageInfo = OutgoingMessageInfo(
      account = accountEntity.email,
      subject = "Fwd: test",
      msg = "My note" + OutgoingMessageInfo.wrapDecryptedSourceSegment(decryptedSourceText),
      hasDecryptedSourceContent = true,
      toRecipients = listOf(InternetAddress("to@example.com")),
      from = InternetAddress(accountEntity.email),
      encryptionType = MessageEncryptionType.STANDARD,
      messageType = MessageType.FORWARD,
      uid = 1000
    )
    val newMsg = runBlocking {
      EmailUtil.prepareNewMsg(session = Session.getInstance(Properties()), info = outgoingMessageInfo)
    }
    newMsg.saveChanges()
    val body = (newMsg.content as Multipart).getBodyPart(0).content as String
    assertEquals("My note", body)
    assertTrue(!body.contains("Decrypted source"))
  }

  @Test
  fun testDecryptedSourceSegmentsRemovedWithoutTouchingUserText() {
    val userTextBefore = "My note\n"
    val userTextAfter = "\nSignature"
    val marked = userTextBefore +
        OutgoingMessageInfo.wrapDecryptedSourceSegment("edited decrypted quote") +
        userTextAfter
    assertEquals(
      userTextBefore + userTextAfter,
      OutgoingMessageInfo.stripDecryptedSourceSegments(marked)
    )
    assertEquals(
      userTextBefore + "edited decrypted quote" + userTextAfter,
      OutgoingMessageInfo.removeDecryptedSourceMarkers(marked)
    )
  }

  @Test
  fun testPrepareForSendingRemovesDecryptedSourceSegmentsAndAttachments() {
    val sourceAttachment = AttachmentInfo(name = "secret.txt", isDecrypted = true)
    val userAttachment = AttachmentInfo(name = "note.txt", isDecrypted = false)
    val markedMsg = "My note" +
        OutgoingMessageInfo.wrapDecryptedSourceSegment("Decrypted source") +
        "\nSignature"
    val outgoingMessageInfo = OutgoingMessageInfo(
      account = "junit@example.com",
      msg = markedMsg,
      quotedTextForReply = OutgoingMessageInfo.wrapDecryptedSourceSegment("Decrypted quote"),
      hasDecryptedSourceContent = true,
      atts = listOf(sourceAttachment, userAttachment),
      forwardedAtts = listOf(sourceAttachment),
      encryptionType = MessageEncryptionType.STANDARD,
      messageType = MessageType.FORWARD
    )
    val prepared = outgoingMessageInfo.prepareForSending()
    assertEquals("My note\nSignature", prepared.msg)
    assertEquals(null, prepared.quotedTextForReply)
    assertEquals(listOf(userAttachment), prepared.atts)
    assertTrue(prepared.forwardedAtts.isNullOrEmpty())

    val encryptedPrepared = outgoingMessageInfo.copy(
      encryptionType = MessageEncryptionType.ENCRYPTED
    ).prepareForSending()
    assertEquals("My noteDecrypted source\nSignature", encryptedPrepared.msg)
    assertEquals("Decrypted quote", encryptedPrepared.quotedTextForReply)
    assertEquals(2, encryptedPrepared.atts?.size)
    assertEquals(1, encryptedPrepared.forwardedAtts?.size)
  }

  companion object {
    private val REPLY_TO_MIME_MESSAGE = """
    Content-Type: text/plain; charset="UTF-8"
    To: receiver@receiver.com
    From: sender@sender.com
    Subject: Original
    Date: Mon, 25 Mar 2019 14:59:11 +0000
    Message-Id: <msg_id@sender.com>
    MIME-Version: 1.0
    
    orig message
    """.trimIndent()
  }
}
