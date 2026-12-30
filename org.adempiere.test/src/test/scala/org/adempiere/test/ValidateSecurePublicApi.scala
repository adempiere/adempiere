package org.adempiere.test

import java.io.{ByteArrayOutputStream, InvalidClassException, IOException, ObjectInputStream, ObjectOutputStream, Serializable}
import java.math.BigDecimal
import java.sql.Timestamp
import java.util.{HashMap, Locale}

import org.compiere.util.Secure
import org.scalatest.GivenWhenThen
import org.scalatest.featurespec.AnyFeatureSpec

/** A serialization tripwire used only to prove that rejected classes are not instantiated. */
private object SecurePublicApiSerializationProbe {
  @volatile var readObjectCalled = false
}

private class SecurePublicApiSerializationProbe extends Serializable {
  private def readObject(probeInputStream: ObjectInputStream): Unit = {
    SecurePublicApiSerializationProbe.readObjectCalled = true
    probeInputStream.defaultReadObject()
  }
}

/** Deterministic regression coverage for the public Secure API, using synthetic values only. */
class ValidateSecurePublicApi extends AnyFeatureSpec with GivenWhenThen {

  private val syntheticValue = "synthetic-value"

  private def serializeIssueReportPayload(issueReportValue: AnyRef): Array[Byte] = {
    val issueReportBytes = new ByteArrayOutputStream()
    val serializationOutputStream = new ObjectOutputStream(issueReportBytes)
    try {
      serializationOutputStream.writeObject(issueReportValue)
      serializationOutputStream.flush()
      issueReportBytes.toByteArray
    } finally {
      serializationOutputStream.close()
    }
  }

  Feature("hash and hexadecimal conversion") {
    Scenario("hash returns a stable checksum for synthetic input") {
      Given("a synthetic key and an empty key")
      When("the public hash method is called")
      val actual = Secure.hash("synthetic-key")

      Then("the checksum is stable and the empty input has the initial value")
      assert(actual == 1139330133)
      assert(Secure.hash("") == 0)
    }

    Scenario("hex conversion preserves unsigned bytes and round-trips") {
      Given("bytes including zero, positive, and negative values")
      val bytes = Array[Byte](0, 1, 15, 16, 127, -128, -1)

      When("the bytes are converted to hexadecimal and back")
      val hex = Secure.convertToHexString(bytes)
      val decoded = Secure.convertHexString(hex.toUpperCase(Locale.ROOT))

      Then("the representation is padded lowercase hex and the bytes are preserved")
      assert(hex == "00010f107f80ff")
      assert(decoded != null)
      assert(decoded.sameElements(bytes))
    }

    Scenario("hex decoding handles empty and malformed input") {
      Given("empty, null, and malformed hexadecimal strings")
      When("the public decoder is called")
      val empty = Secure.convertHexString("")
      val nullInput = Secure.convertHexString(null)
      val malformed = Secure.convertHexString("not-hex")

      Then("each case returns null without throwing")
      assert(empty == null)
      assert(nullInput == null)
      assert(malformed == null)
    }
  }

  Feature("string encryption and decryption") {
    Scenario("a synthetic string has a stable ciphertext and decrypts") {
      Given("a synthetic value and the public Secure cipher")
      val secure = new Secure()

      When("the value is encrypted and the ciphertext is decrypted")
      val encrypted = secure.encrypt(syntheticValue)

      Then("the deterministic ciphertext and original value are preserved")
      assert(encrypted == "af4d04b9c7e4c7e2c7f439812db16029")
      assert(secure.decrypt(encrypted) == syntheticValue)
    }

    Scenario("clear text is returned by decryption") {
      Given("a value that is not hexadecimal ciphertext")
      val secure = new Secure()

      When("the value is passed to decryption")
      val decrypted = secure.decrypt(syntheticValue)

      Then("the clear value is retained")
      assert(decrypted == syntheticValue)
    }
  }

  Feature("typed encryption pass-through") {
    Scenario("Integer values are returned unchanged") {
      Given("a synthetic Integer")
      val secure = new Secure()
      val value = Integer.valueOf(123456)

      When("both typed operations are called")
      val encrypted = secure.encrypt(value)
      val decrypted = secure.decrypt(value)

      Then("the same value is passed through")
      assert(encrypted eq value)
      assert(decrypted eq value)
    }

    Scenario("BigDecimal values are returned unchanged") {
      Given("a synthetic BigDecimal with a fixed scale")
      val secure = new Secure()
      val value = new BigDecimal("12345.6700")

      When("both typed operations are called")
      val encrypted = secure.encrypt(value)
      val decrypted = secure.decrypt(value)

      Then("the same numeric value and scale are passed through")
      assert(encrypted.compareTo(value) == 0)
      assert(decrypted.compareTo(value) == 0)
      assert(encrypted.scale == value.scale)
      assert(decrypted.scale == value.scale)
    }

    Scenario("Timestamp values are returned unchanged") {
      Given("a synthetic Timestamp")
      val secure = new Secure()
      val value = new Timestamp(123456789L)

      When("both typed operations are called")
      val encrypted = secure.encrypt(value)
      val decrypted = secure.decrypt(value)

      Then("the same value is passed through")
      assert(encrypted eq value)
      assert(decrypted eq value)
    }
  }

  Feature("digest helpers") {
    Scenario("getDigest returns the MD5 hexadecimal digest") {
      Given("a synthetic ASCII value")
      val secure = new Secure()

      When("the digest is calculated twice")
      val first = secure.getDigest(syntheticValue)
      val second = secure.getDigest(syntheticValue)

      Then("the known digest is returned deterministically")
      assert(first == "fc6888f9f009c27891ae1a92b9031b79")
      assert(second == first)
    }

    Scenario("getSHA512Hash applies the salt and iterations") {
      Given("a synthetic value, salt, and three additional iterations")
      val secure = new Secure()
      val salt = Array[Byte](0, 1, 2, 3, 4, 5, 6, 7)

      When("the SHA-512 hash is calculated")
      val actual = secure.getSHA512Hash(3, syntheticValue, salt)

      Then("the known salted, iterated digest is returned")
      assert(actual == "709aebfee2f8e029631c564ba5a4fbd4b6d7e2d7d5b63cc75b1c0d19e78317fe4c37a144c5a85e387006ca8482e3bd7b6989b86db9a5d26395aa21274be68591")
    }

    Scenario("isDigest accepts only 32-character hexadecimal values") {
      Given("a valid digest and invalid synthetic values")
      val secure = new Secure()
      val digest = secure.getDigest(syntheticValue)

      When("the validator is called")
      val validLowerCase = secure.isDigest(digest)
      val validUpperCase = secure.isDigest(digest.toUpperCase(Locale.ROOT))
      val wrongLength = secure.isDigest("short")
      val nonHex = secure.isDigest("gggggggggggggggggggggggggggggggg")
      val nullInput = secure.isDigest(null)

      Then("only valid hexadecimal digests are accepted")
      assert(validLowerCase)
      assert(validUpperCase)
      assert(!wrongLength)
      assert(!nonHex)
      assert(!nullInput)
    }
  }

  Feature("HashMap deserialization") {
    Scenario("issue #4577: a serialized string map round-trips") {
      Given("a synthetic HashMap containing string keys and values")
      val input = new HashMap[String, String]()
      input.put("first", "one")
      input.put("second", "two")

      When("the public deserializer reads the serialized map")
      val decoded = Secure.deserializeHashMap(serializeIssueReportPayload(input))

      Then("all entries are preserved")
      assert(decoded != null)
      assert(decoded == input)
    }

    Scenario("issue #4577: null and non-map roots are handled") {
      Given("null bytes and a serialized String root")
      When("the public deserializer is called")
      val nullInput = Secure.deserializeHashMap(null)
      val stringRoot = Secure.deserializeHashMap(serializeIssueReportPayload("synthetic-root"))

      Then("both cases return null")
      assert(nullInput == null)
      assert(stringRoot == null)
    }

    Scenario("issue #4577: an unexpected class is rejected before its callback runs") {
      Given("a serialized map containing a harmless serialization probe")
      SecurePublicApiSerializationProbe.readObjectCalled = false
      val input = new HashMap[String, AnyRef]()
      input.put("synthetic", new SecurePublicApiSerializationProbe)
      val issueReportBytes = serializeIssueReportPayload(input)

      When("the public deserializer reads the map")
      val thrown = intercept[IOException] {
        Secure.deserializeHashMap(issueReportBytes)
      }

      Then("the class filter rejects it without invoking readObject")
      assert(thrown != null)
      assert(!SecurePublicApiSerializationProbe.readObjectCalled)
    }

    Scenario("issue #4577: shared String instances survive HashMap deserialization") {
      Given("a HashMap<String,String> whose values share one String instance")
      val sharedValue = new String("shared")
      val input = new HashMap[String, String]()
      input.put("IssueSummary", sharedValue)
      input.put("Name", sharedValue)

      When("the public deserializer reads the serialized map")
      val decoded = Secure.deserializeHashMap(serializeIssueReportPayload(input))

      Then("the map and shared String reference are preserved")
      assert(decoded != null)
      assert(decoded == input)
      assert(decoded.get("IssueSummary") eq decoded.get("Name"))
    }

    Scenario("issue #4577: an oversized Map.Entry array is rejected") {
      Given("a HashMap with more than 256 entries")
      val input = new HashMap[String, String]()
      for (index <- 0 until 257) {
        input.put(new String(s"key-$index"), new String(s"value-$index"))
      }

      When("the public deserializer reads the serialized map")
      val thrown = intercept[InvalidClassException] {
        Secure.deserializeHashMap(serializeIssueReportPayload(input))
      }

      Then("the Map.Entry array length limit rejects it")
      assert(thrown != null)
    }

  }
}
