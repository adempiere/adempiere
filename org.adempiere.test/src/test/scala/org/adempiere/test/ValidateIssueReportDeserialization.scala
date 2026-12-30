package org.adempiere.test

import java.io.{ByteArrayOutputStream, ObjectInputStream, ObjectOutputStream, Serializable}
import java.util.{HashMap, Properties}

import org.compiere.model.MIssue
import org.compiere.util.Secure
import org.scalatest.GivenWhenThen
import org.scalatest.featurespec.AnyFeatureSpec

/** A harmless serialization tripwire: it records whether deserialization reached this class. */
private object IssueReportDeserializationProbe {
  @volatile var readObjectCalled = false
}

private class IssueReportDeserializationProbe extends Serializable {
  private def readObject(probeInputStream: ObjectInputStream): Unit = {
    IssueReportDeserializationProbe.readObjectCalled = true
    probeInputStream.defaultReadObject()
  }
}

/** Regression guard for the ISSUE parameter of the issue-report flow. */
class ValidateIssueReportDeserialization extends AnyFeatureSpec with GivenWhenThen {

  private def serializeIssueReportHex(issueReportValue: AnyRef): String = {
    val issueReportBytes = new ByteArrayOutputStream()
    val issueReportOutputStream = new ObjectOutputStream(issueReportBytes)
    try {
      issueReportOutputStream.writeObject(issueReportValue)
      issueReportOutputStream.flush()
      Secure.convertToHexString(issueReportBytes.toByteArray)
    } finally {
      issueReportOutputStream.close()
    }
  }

  Feature("ISSUE deserialization accepts only the expected string map") {

    Scenario("issue #4577: a different serialized value type is rejected before readObject runs") {
      Given("an ISSUE value containing a harmless non-String serialization probe")
      IssueReportDeserializationProbe.readObjectCalled = false
      val input = new HashMap[String, AnyRef]()
      input.put("IssueSummary", new IssueReportDeserializationProbe)
      val hexInput = serializeIssueReportHex(input)

      When("the public MIssue factory receives the ISSUE value")
      val issue = MIssue.create(new Properties(), hexInput)

      Then("the unexpected value is rejected without invoking its deserialization callback")
      assert(!IssueReportDeserializationProbe.readObjectCalled,
        "the ISSUE decoder must reject classes other than HashMap and String before readObject")
      assert(issue == null, "an invalid ISSUE value must not create an issue")
    }

    Scenario("issue #4577: malformed hex is rejected") {
      Given("an ISSUE value that is not valid hexadecimal")

      When("the public MIssue factory receives it")
      val issue = MIssue.create(new Properties(), "not-hex")

      Then("no issue is created")
      assert(issue == null, "malformed hex must not create an issue")
    }

    Scenario("issue #4577: a serialized value with the wrong root type is rejected") {
      Given("a serialized String instead of a HashMap")
      val hexInput = serializeIssueReportHex("not a map")

      When("the public MIssue factory receives it")
      val issue = MIssue.create(new Properties(), hexInput)

      Then("no issue is created")
      assert(issue == null, "a non-HashMap root must not create an issue")
    }

    Scenario("issue #4577: a serialized HashMap of strings remains valid") {
      Given("the existing serialized representation of an issue report")
      val input = new HashMap[String, String]()
      input.put("IssueSummary", "valid issue")
      input.put("Name", "GardenWorld")

      When("the public decoder reads the same bytes")
      val decoded = Secure.deserializeHashMap(Secure.convertHexString(serializeIssueReportHex(input)))

      Then("all string keys and values are preserved")
      assert(decoded != null, "a valid HashMap<String,String> must still be accepted")
      assert(decoded == input, "valid issue-report entries must survive decoding unchanged")
    }

    Scenario("issue #4577: an empty HashMap of strings remains valid") {
      Given("an empty serialized HashMap")
      val input = new HashMap[String, String]()

      When("the public decoder reads it")
      val decoded = Secure.deserializeHashMap(Secure.convertHexString(serializeIssueReportHex(input)))

      Then("the empty map is preserved")
      assert(decoded != null, "an empty HashMap<String,String> must still be accepted")
      assert(decoded.isEmpty, "decoding must not add entries to an empty map")
    }
  }
}
