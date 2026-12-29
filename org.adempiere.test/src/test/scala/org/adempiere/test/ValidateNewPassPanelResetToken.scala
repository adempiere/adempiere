package org.adempiere.test

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Paths}
import java.util.regex.{Matcher, Pattern}

import org.scalatest.featurespec.AnyFeatureSpec
import org.scalatest.GivenWhenThen

/**
 * Regression guard for GHSA-4wpj-qvf7-mmcw: NewPassPanel.init()
 * validated the URL reset token only to disable the OK button, and
 * LoginWindow.onOK (Enter) called NewPassPanel.validateLogin(),
 * which changed the password with MUser.get / setPassword / save
 * without re-validating the token. An invalid token plus Enter
 * therefore reset a user's password.
 *
 * The guard reads the NewPassPanel.java source (same pattern as
 * ValidateWebLoginPanelLocalization) and pins the post-fix state:
 * validateLogin re-validates the stored token on the server before
 * any password mutation and returns early on an invalid token,
 * init() records the token and its validity in instance fields and
 * always attaches the message label (so a token expiring between
 * init() and submit is visible), and a successful password change
 * redeems the single-use token in the same transaction as the
 * password save with a conditional ExpireDate UPDATE (not by
 * deleting it or saving a separately expired row), keeping the row
 * as audit evidence because AD_Token has no IsActive column.
 * It runs without a database or a ZK session.
 */
class ValidateNewPassPanelResetToken extends AnyFeatureSpec with GivenWhenThen {

  private val newPassPanelSource =
    "zkwebui/WEB-INF/src/org/adempiere/webui/panel/NewPassPanel.java"

  /** The forked test JVM may start from any working directory (repo root
   * or subproject), so resolve the source relative to the repo root. */
  private def repoRoot(): java.nio.file.Path = {
    var dir = Paths.get("").toAbsolutePath()
    while (dir != null) {
      if (Files.exists(dir.resolve(newPassPanelSource)))
        return dir
      dir = dir.getParent()
    }
    fail("repo root containing " + newPassPanelSource + " not found")
  }

  private val source: String =
    Files.readString(repoRoot().resolve(newPassPanelSource), StandardCharsets.UTF_8)

  /** Text from startMarker (inclusive) up to endMarker (exclusive). */
  private def regionOf(startMarker: String, endMarker: String): String = {
    val start = source.indexOf(startMarker)
    assert(start >= 0, startMarker + " not found in " + newPassPanelSource)
    val end = source.indexOf(endMarker, start + 1)
    assert(end >= 0, endMarker + " not found after " + startMarker)
    source.substring(start, end)
  }

  private val validateLoginRegion = regionOf(
    "public void validateLogin()",
    "private String getUpdateTimeoutTextScript()")

  private val initRegion = regionOf(
    "private void init()",
    "private void initComponents()")

  /** All declared instance field names, from `private <type> <name>;`. */
  private def declaredFieldNames(fieldType: String): Set[String] = {
    val pattern = Pattern.compile(
      "(?m)^\\s*private\\s+" + Pattern.quote(fieldType) + "\\s+(\\w+)\\s*;")
    val matcher = pattern.matcher(source)
    val names = scala.collection.mutable.Set.empty[String]
    while (matcher.find()) names += matcher.group(1)
    names.toSet
  }

  private val stringTokenFields: Set[String] =
    declaredFieldNames("String").filter(_.toLowerCase.contains("token"))
  private val booleanValidityFields: Set[String] =
    declaredFieldNames("boolean").filter { name =>
      val lower = name.toLowerCase
      lower.contains("token") || lower.contains("valid")
    }

  private def assignsField(region: String, field: String): Boolean =
    Pattern.compile("(^|[^\\w.])" + Pattern.quote(field) + "\\s*=|this\\." +
      Pattern.quote(field) + "\\s*=").matcher(region).find()

  private val revalidationCall =
    "TokenGeneratorHandler.getInstance().validateToken(MADTokenDefinition.TOKENTYPE_URLTokenUsedAsURL"
  private val revalidationIndex = validateLoginRegion.indexOf(revalidationCall)
  private val mUserGetIndex = validateLoginRegion.indexOf("MUser.get")
  private val setPasswordIndex = validateLoginRegion.indexOf("setPassword")
  private val userSaveIndex = validateLoginRegion.indexOf("user.saveEx()")

  /** Text between the re-validation call and the first password mutation. */
  private def guardRegion: String = {
    if (revalidationIndex < 0 || mUserGetIndex < 0)
      ""
    else
      validateLoginRegion.substring(revalidationIndex, mUserGetIndex)
  }

  Feature("validateLogin re-validates the reset token before mutating (GHSA-4wpj-qvf7-mmcw, S1)") {

    Scenario("the URL token is re-validated before MUser.get, setPassword and save") {
      Given("the Enter/onOK path reaches validateLogin")
      When("a password change is attempted")
      Then("the token is re-validated on the server first")
      assert(revalidationIndex >= 0,
        "validateLogin must re-validate with TokenGeneratorHandler.validateToken(TOKENTYPE_URLTokenUsedAsURL, ...)")
      assert(mUserGetIndex >= 0, "validateLogin must still load the user with MUser.get")
      assert(setPasswordIndex >= 0, "validateLogin must still call setPassword")
      assert(userSaveIndex >= 0, "validateLogin must still call user.saveEx()")
      assert(revalidationIndex < mUserGetIndex,
        "token re-validation must come before MUser.get")
      assert(revalidationIndex < setPasswordIndex,
        "token re-validation must come before setPassword")
      assert(revalidationIndex < userSaveIndex,
        "token re-validation must come before user.saveEx()")
    }

    Scenario("an invalid, null, expired or throwing validation returns without changing the password") {
      Given("the token re-validation runs before any mutation")
      When("the stored token is null, invalid, expired or validation throws")
      Then("validateLogin reports Token Not Valid and returns before MUser.get")
      assert(revalidationIndex >= 0, "validateLogin must re-validate the token")
      assert(!guardRegion.isEmpty, "a guard must sit between re-validation and MUser.get")
      assert(guardRegion.contains("return"),
        "validateLogin must return early when the token is invalid")
      assert(guardRegion.contains("\"Token Not Valid\""),
        "an invalid token must set lblMsgToken to Token Not Valid")
      assert(validateLoginRegion.indexOf("try {") >= 0 &&
        validateLoginRegion.indexOf("try {") < revalidationIndex,
        "token re-validation must run inside the single outer try so a validation Exception is handled by the outer catch")
      assert(Pattern.compile("==\\s*null|!=\\s*null").matcher(guardRegion).find() ||
        guardRegion.contains("!tokenValid") || guardRegion.contains("!isValid"),
        "the guard must reject a null token or a failed validation")
      assert(guardRegion.contains("if (!tokenValid)"),
        "validateLogin must guard with the exact check if (!tokenValid)")
      assert(!validateLoginRegion.contains("!tokenValid &&"),
        "validateLogin must not combine the token guard with other conditions (no !tokenValid &&)")
    }
  }

  Feature("init() records the token and its validity in instance state (GHSA-4wpj-qvf7-mmcw, S2)") {

    Scenario("the initial token check is stored in instance fields") {
      Given("the panel is initialized from the URL parameters")
      When("init() checks the token")
      Then("the token and its validity are recorded in instance fields")
      assert(stringTokenFields.nonEmpty,
        "a private String instance field must hold the URL token")
      assert(booleanValidityFields.nonEmpty,
        "a private boolean instance field must hold the token validity")
      assert(stringTokenFields.exists(assignsField(initRegion, _)),
        "init() must store the URL token in an instance field")
      assert(booleanValidityFields.exists(assignsField(initRegion, _)),
        "init() must store the token validity in an instance field")
    }

    Scenario("the disabled OK button remains only a UI hint") {
      Given("the initial token check fails")
      When("init() renders the panel")
      Then("the OK button is disabled and Token Not Valid is shown, as before")
      assert(initRegion.contains("setEnabled(false)"),
        "init() must still disable the OK button for an invalid token")
      assert(initRegion.contains("\"Token Not Valid\""),
        "init() must still show Token Not Valid for an invalid token")
      assert(initRegion.contains(revalidationCall),
        "init() must still perform its initial token check")
    }

    Scenario("the message label is attached unconditionally, before the validity check") {
      Given("init() builds the message area")
      When("the initial token check runs")
      Then("lblMsgToken is appended exactly once, before the if(!tokenValid) block, so a later rejection is visible")
      var attachCount = 0
      var attachIndex = initRegion.indexOf("td.appendChild(lblMsgToken)")
      while (attachIndex >= 0) {
        attachCount += 1
        attachIndex = initRegion.indexOf("td.appendChild(lblMsgToken)", attachIndex + 1)
      }
      assert(attachCount == 1,
        "init() must append lblMsgToken exactly once, found " + attachCount)
      val invalidBlockIndex = initRegion.indexOf("if(!tokenValid)")
      assert(invalidBlockIndex >= 0,
        "init() must keep an if(!tokenValid) block for the invalid-token case")
      assert(initRegion.indexOf("td.appendChild(lblMsgToken)") < invalidBlockIndex,
        "init() must attach lblMsgToken before the if(!tokenValid) block, not only inside it")
    }
  }

  Feature("a successful password change invalidates the token (GHSA-4wpj-qvf7-mmcw, S3)") {

    Scenario("the used token is redeemed in the same transaction as the password save, and the validity flag cleared after commit") {
      Given("the token re-validation passed and the new password is saved")
      When("validateLogin commits the password change")
      Then("the MADToken row is conditionally expired in the same transaction and the in-panel validity flag is cleared after commit")
      assert(userSaveIndex >= 0, "validateLogin must still call user.saveEx()")
      assert(!validateLoginRegion.contains("user.save();"),
        "the password must be saved with user.saveEx() (checked), not the unchecked user.save()")
      assert(!validateLoginRegion.contains("deleteEx"),
        "the used token must be invalidated by expiry, not deleted with deleteEx")
      assert(!validateLoginRegion.contains("usedToken.saveEx()"),
        "the used token must be invalidated with a conditional UPDATE, not usedToken.saveEx()")
      assert(!validateLoginRegion.contains("setExpireDate"),
        "the used token must be invalidated with a conditional UPDATE, not setExpireDate on a separately saved row")
      assert(validateLoginRegion.contains("Trx.createTrxName()"),
        "validateLogin must create a transaction name for the password change and token redemption")
      val setTrxIndex = validateLoginRegion.indexOf("user.set_TrxName(trxName)")
      assert(setTrxIndex >= 0,
        "validateLogin must bind the user save to the transaction with user.set_TrxName(trxName)")
      assert(setTrxIndex < userSaveIndex,
        "user.set_TrxName(trxName) must come before user.saveEx()")
      val afterSave =
        if (userSaveIndex >= 0) validateLoginRegion.substring(userSaveIndex) else ""
      assert(afterSave.contains("new Query"),
        "redemption must load the MADToken row with a Query")
      assert(afterSave.contains("MADToken.COLUMNNAME_TokenValue"),
        "the Query must bind MADToken by TokenValue")
      assert(afterSave.contains("MADToken.COLUMNNAME_AD_User_ID"),
        "the Query must bind MADToken by AD_User_ID")
      assert(afterSave.contains("DB.executeUpdateEx"),
        "redemption must use DB.executeUpdateEx for the conditional token expiry")
      assert(afterSave.contains("UPDATE AD_Token"),
        "redemption must run an UPDATE on AD_Token")
      assert(afterSave.contains("ExpireDate > ?"),
        "redemption must only expire a token whose ExpireDate is still in the future (single-use)")
      val commitIndex = afterSave.indexOf("Trx.get(trxName, false).commit(true)")
      assert(commitIndex >= 0,
        "validateLogin must commit the transaction with Trx.get(trxName, false).commit(true)")
      assert(validateLoginRegion.contains(".rollback(true)"),
        "validateLogin must roll the transaction back with .rollback(true) on failure")
      val afterCommit =
        if (commitIndex >= 0) afterSave.substring(commitIndex) else ""
      assert(booleanValidityFields.exists { field =>
        val pattern = Pattern.compile(
          "(^|[^\\w.])" + Pattern.quote(field) + "\\s*=\\s*false|this\\." +
            Pattern.quote(field) + "\\s*=\\s*false")
        pattern.matcher(afterCommit).find()
      }, "the in-panel token validity flag must be cleared after the transaction commits")
    }
  }

  Feature("validateLogin uses a single outer try/catch for the whole body (GHSA-4wpj-qvf7-mmcw, S3)") {

    Scenario("the whole validateLogin body runs in one try with AdempiereException then generic Exception catches") {
      Given("validateLogin re-validates the token, saves the password and invalidates the token")
      When("any step in the body fails")
      Then("the single outer catch reports the failure instead of propagating it")
      val adempiereCatchIndexForTry = validateLoginRegion.indexOf("catch (AdempiereException")
      assert(adempiereCatchIndexForTry >= 0,
        "validateLogin must have a catch (AdempiereException ...) clause")
      var tryCount = 0
      var tryIndex = validateLoginRegion.indexOf("try {")
      while (tryIndex >= 0 && tryIndex < adempiereCatchIndexForTry) {
        tryCount += 1
        tryIndex = validateLoginRegion.indexOf("try {", tryIndex + 1)
      }
      assert(tryCount == 1,
        "validateLogin must contain exactly one \"try {\" before the catches for the whole method body, found " + tryCount)
      val adempiereCatchIndex = validateLoginRegion.indexOf("catch (AdempiereException")
      assert(adempiereCatchIndex >= 0,
        "validateLogin must have a catch (AdempiereException ...) clause")
      // Match the outer generic catch by its parameter name: the
      // rollback guard inside the AdempiereException catch uses
      // catch (Exception ignored), which must not be mistaken for it.
      val genericCatchIndex = validateLoginRegion.indexOf("catch (Exception e", adempiereCatchIndex + 1)
      assert(genericCatchIndex >= 0,
        "validateLogin must have a generic catch (Exception ...) clause after the AdempiereException catch")
      assert(adempiereCatchIndex < genericCatchIndex,
        "the AdempiereException catch must precede the generic Exception catch")
      val adempiereCatchBody =
        validateLoginRegion.substring(adempiereCatchIndex, genericCatchIndex)
      assert(adempiereCatchBody.contains("\"SaveError\""),
        "the AdempiereException catch must fall back to SaveError when there is no message")
      assert(adempiereCatchBody.contains("return"),
        "the AdempiereException catch must return instead of propagating")
      val genericCatchBody = validateLoginRegion.substring(genericCatchIndex)
      assert(genericCatchBody.contains("lblMsgToken.setValue(\"Error\")"),
        "the generic Exception catch must display Error")
      assert(genericCatchBody.contains("return"),
        "the generic Exception catch must return instead of propagating")
      assert(validateLoginRegion.substring(adempiereCatchIndex).contains(".rollback(true)"),
        "the outer catches must roll back the transaction with .rollback(true) when trxName is set")
    }
  }

  Feature("unrelated validateLogin behaviour is preserved (GHSA-4wpj-qvf7-mmcw, S5)") {

    Scenario("the password match, BrowserToken and role login flow are unchanged") {
      Given("validateLogin runs its original checks")
      When("the new passwords differ, or the BrowserToken session check runs")
      Then("those behaviours remain as they were")
      assert(validateLoginRegion.contains("Password not are equals"),
        "the two-passwords-must-match check must remain")
      assert(validateLoginRegion.contains("BrowserToken.validateToken"),
        "the BrowserToken session check must remain")
      assert(validateLoginRegion.contains("loginOk"),
        "the role login flow (loginOk) must remain")
    }
  }
}
