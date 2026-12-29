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
 * password save through the MADToken model (check the row's
 * ExpireDate, then setExpireDate + saveEx; no raw UPDATE, no
 * delete), wrapped in a Vavr Try around Trx.run (not by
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

    Scenario("the used token is redeemed in the same transaction as the password save, and the validity flag cleared after Trx.run") {
      Given("the token re-validation passed and the new password is saved")
      When("validateLogin runs the password change in a Trx.run block")
      Then("the MADToken row is expired through the model in the same Trx.run block wrapped in a Try, and the validity flag is cleared after the Try")
      assert(userSaveIndex >= 0, "validateLogin must still call user.saveEx()")
      assert(!validateLoginRegion.contains("user.save();"),
        "the password must be saved with user.saveEx() (checked), not the unchecked user.save()")
      assert(!validateLoginRegion.contains("deleteEx"),
        "the used token must be invalidated by expiry, not deleted with deleteEx")
      assert(!validateLoginRegion.contains("executeUpdateEx"),
        "the used token must be redeemed through the MADToken model, not a raw DB.executeUpdateEx")
      assert(!validateLoginRegion.contains("UPDATE AD_Token"),
        "the used token must be redeemed through the MADToken model, not a raw UPDATE AD_Token")
      assert(!validateLoginRegion.contains("DB."),
        "validateLogin must not use DB directly after the raw-SQL redemption was replaced by the MADToken model")
      assert(!source.contains("import org.compiere.util.DB;"),
        "the DB import must be removed once validateLogin no longer uses DB")
      assert(source.contains("import io.vavr.control.Try;"),
        "validateLogin must import io.vavr.control.Try")
      assert(!validateLoginRegion.contains("Trx.createTrxName"),
        "validateLogin must not create the transaction manually with Trx.createTrxName; use Trx.run(...)")
      assert(!validateLoginRegion.contains("Trx.get("),
        "validateLogin must not commit or roll back manually with Trx.get(...); Trx.run handles that")
      assert(!validateLoginRegion.contains(".rollback(true)"),
        "validateLogin must not roll back manually; Trx.run rolls back on any exception")
      assert(!validateLoginRegion.contains(".commit(true)"),
        "validateLogin must not commit manually; Trx.run commits on success")
      val tryOfMatcher = Pattern.compile("Try(\\.<[^>]+>)?\\.?of\\(").matcher(validateLoginRegion)
      val tryOfIndex = if (tryOfMatcher.find()) tryOfMatcher.start() else -1
      assert(tryOfIndex >= 0,
        "validateLogin must wrap the password change and token redemption in a Try.of(...) block")
      val trxRunIndex = validateLoginRegion.indexOf("Trx.run(")
      assert(trxRunIndex >= 0,
        "validateLogin must run the password change and token redemption in a Trx.run(...) block")
      assert(tryOfIndex < trxRunIndex,
        "Try.of(...) must wrap the Trx.run(...) block")
      val lambdaParamMatcher = Pattern.compile("Trx\\.run\\(\\s*([a-z]+(?:[A-Z][a-zA-Z]*)+)\\s*->").matcher(validateLoginRegion)
      assert(lambdaParamMatcher.find(),
        "Trx.run must use a lambda with a descriptive camelCase transaction parameter (not a bare abbreviation)")
      val transactionParam = lambdaParamMatcher.group(1)
      assert(transactionParam != "trxName",
        "the Trx.run lambda parameter must be a descriptive camelCase name, not trxName")
      val setTrxIndex = validateLoginRegion.indexOf("user.set_TrxName(" + transactionParam + ")")
      assert(setTrxIndex >= 0,
        "validateLogin must bind the user save to the transaction with user.set_TrxName(" + transactionParam + ")")
      assert(setTrxIndex < userSaveIndex,
        "user.set_TrxName(" + transactionParam + ") must come before user.saveEx()")
      assert(trxRunIndex < setTrxIndex,
        "Trx.run must open before user.set_TrxName(" + transactionParam + ")")
      val afterSave =
        if (userSaveIndex >= 0) validateLoginRegion.substring(userSaveIndex) else ""
      assert(afterSave.contains("new Query"),
        "redemption must load the MADToken row with a Query")
      assert(afterSave.contains("MADToken.COLUMNNAME_TokenValue"),
        "the Query must bind MADToken by TokenValue")
      assert(afterSave.contains("MADToken.COLUMNNAME_AD_User_ID"),
        "the Query must bind MADToken by AD_User_ID")
      assert(afterSave.contains("resetTokenRecord == null"),
        "redemption must throw when the MADToken row is missing")
      assert(afterSave.contains("resetTokenRecord.getExpireDate()"),
        "redemption must check the loaded MADToken row's ExpireDate")
      assert(afterSave.contains("resetTokenRecord.getExpireDate() == null"),
        "redemption must reject a MADToken row with no ExpireDate")
      assert(afterSave.contains("!resetTokenRecord.getExpireDate().after(currentTimestamp)"),
        "redemption must only expire a token whose ExpireDate is still in the future (single-use)")
      assert(afterSave.contains("resetTokenRecord.setExpireDate(currentTimestamp)"),
        "redemption must expire the loaded MADToken row through setExpireDate(currentTimestamp)")
      assert(afterSave.contains("resetTokenRecord.saveEx()"),
        "redemption must persist the expired MADToken row through saveEx()")
      assert(afterSave.contains(transactionParam),
        "the token Query must use the Trx.run transaction name")
      val passwordResetTryIndex = validateLoginRegion.indexOf("passwordResetTry")
      assert(passwordResetTryIndex >= 0 && passwordResetTryIndex < trxRunIndex,
        "the Trx.run block must be assigned to a passwordResetTry Try")
      val isFailureIndex = validateLoginRegion.indexOf("passwordResetTry.isFailure()")
      assert(isFailureIndex >= 0 && isFailureIndex > trxRunIndex,
        "validateLogin must check passwordResetTry.isFailure() after the Try.of/Trx.run block")
      val tryFailureRegion =
        if (tryOfIndex >= 0 && isFailureIndex > tryOfIndex)
          validateLoginRegion.substring(tryOfIndex, isFailureIndex)
        else ""
      assert(!tryFailureRegion.isEmpty,
        "a Try failure region must sit between Try.of(...) and the isFailure() check")
      assert(tryFailureRegion.contains(".onFailure(throwable ->"),
        "the Try must handle failures with .onFailure(throwable -> ...)")
      assert(tryFailureRegion.contains("instanceof AdempiereException"),
        "the Try onFailure must distinguish AdempiereException failures from generic ones")
      assert(tryFailureRegion.contains("\"SaveError\""),
        "the Try onFailure must fall back to SaveError for an AdempiereException without a message")
      assert(tryFailureRegion.contains("lblMsgToken.setValue(\"Error\")"),
        "the Try onFailure must display Error for non-AdempiereException failures")
      assert(tryFailureRegion.contains("lblMsgToken.setValue("),
        "the Try onFailure must display the failure on lblMsgToken")
      assert(validateLoginRegion.substring(isFailureIndex, isFailureIndex + 80).contains("return"),
        "validateLogin must return when passwordResetTry.isFailure()")
      val afterTry =
        if (isFailureIndex >= 0) validateLoginRegion.substring(isFailureIndex) else ""
      assert(booleanValidityFields.exists { field =>
        val pattern = Pattern.compile(
          "(^|[^\\w.])" + Pattern.quote(field) + "\\s*=\\s*false|this\\." +
            Pattern.quote(field) + "\\s*=\\s*false")
        pattern.matcher(afterTry).find()
      }, "the in-panel token validity flag must be cleared after the Try failure check")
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
      // Match the outer generic catch by its parameter name.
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
      assert(!validateLoginRegion.substring(adempiereCatchIndex).contains(".rollback(true)"),
        "the outer catches must not roll back manually; Trx.run rolls back on any exception")
      assert(!validateLoginRegion.substring(adempiereCatchIndex).contains("Trx.get("),
        "the outer catches must not use Trx.get(...); Trx.run handles commit and rollback")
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
