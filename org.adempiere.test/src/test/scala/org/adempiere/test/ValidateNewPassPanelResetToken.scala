package org.adempiere.test

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Paths}
import java.util.regex.Pattern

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
 * delete), wrapped in a Vavr Try around Trx.run, keeping the row
 * as audit evidence because AD_Token has no IsActive column. The
 * MUser is request-owned: it is constructed inside Trx.run with
 * the transaction name inside the changePasswordAndRedeemResetToken
 * helper, and the helper returns the loaded user so validateLogin
 * works through a Try<MUser> instead of an AtomicReference holder,
 * never loaded with the cached MUser.get before the transaction,
 * and DBException failures display only the generic "Error" so
 * SQL/database details do not leak.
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

  // ------------------------------------------------------------------
  // Method regions, extracted once
  // ------------------------------------------------------------------

  /** Text from startMarker (inclusive) up to endMarker (exclusive). */
  private def regionOf(startMarker: String, endMarker: String): String = {
    val start = source.indexOf(startMarker)
    assert(start >= 0, startMarker + " not found in " + newPassPanelSource)
    val end = source.indexOf(endMarker, start + 1)
    assert(end >= 0, endMarker + " not found after " + startMarker)
    source.substring(start, end)
  }

  private val validateLoginRegion: String = regionOf(
    "public void validateLogin()",
    "private String getUpdateTimeoutTextScript()")

  /** Like regionOf, but "" when the helper is absent so scenarios fail individually. */
  private def regionOfOrEmpty(startMarker: String, endMarker: String): String = {
    val start = source.indexOf(startMarker)
    if (start < 0) return ""
    val end = source.indexOf(endMarker, start + 1)
    if (end < 0) source.substring(start) else source.substring(start, end)
  }

  private val helperRegion: String = regionOfOrEmpty(
    "private MUser changePasswordAndRedeemResetToken",
    "public String getTypedPassword()")

  private val initRegion: String = regionOf(
    "private void init()",
    "private void initComponents()")

  // ------------------------------------------------------------------
  // Small assertion helpers (instead of repeated inline .contains chains)
  // ------------------------------------------------------------------

  private def mustContain(region: String, needle: String, why: String): Unit =
    assert(region.contains(needle), why + " (missing: " + needle + ")")

  private def mustNotContain(region: String, needle: String, why: String): Unit =
    assert(!region.contains(needle), why + " (unexpected: " + needle + ")")

  private def mustBeBefore(region: String, first: String, second: String, why: String): Unit = {
    val firstIndex = region.indexOf(first)
    val secondIndex = region.indexOf(second)
    assert(firstIndex >= 0, why + " (missing: " + first + ")")
    assert(secondIndex >= 0, why + " (missing: " + second + ")")
    assert(firstIndex < secondIndex, why + " (" + first + " must come before " + second + ")")
  }

  private def countOccurrences(region: String, needle: String): Int = {
    var count = 0
    var index = region.indexOf(needle)
    while (index >= 0) {
      count += 1
      index = region.indexOf(needle, index + needle.length)
    }
    count
  }

  private def substringIfValid(region: String, from: Int, to: Int): String =
    if (from >= 0 && to > from) region.substring(from, to) else ""

  private def window(region: String, from: Int, length: Int): String =
    if (from >= 0 && length > 0) region.substring(from, math.min(from + length, region.length))
    else ""

  /** Text from startNeedle to endNeedle (end exclusive); "" if either is missing. */
  private def between(region: String, startNeedle: String, endNeedle: String): String = {
    val start = region.indexOf(startNeedle)
    if (start < 0) return ""
    val end = region.indexOf(endNeedle, start + startNeedle.length)
    if (end < 0) region.substring(start) else region.substring(start, end)
  }

  private def after(region: String, needle: String): String = {
    val index = region.indexOf(needle)
    if (index < 0) "" else region.substring(index)
  }

  private def before(region: String, needle: String): String = {
    val index = region.indexOf(needle)
    if (index < 0) "" else region.substring(0, index)
  }

  /** Interior of the brace block following the first `instanceof DBException`
   * check in the region ("" when absent or unbalanced), plus the text
   * immediately after that block with leading whitespace trimmed. */
  private def dbExceptionBranchAndAfter(region: String): (String, String) = {
    val start = region.indexOf("instanceof DBException")
    if (start < 0) return ("", "")
    val open = region.indexOf("{", start)
    if (open < 0) return ("", "")
    var depth = 0
    var sourceCharacterIndex = open
    var found = false
    var branch = ""
    var after = ""
    while (sourceCharacterIndex < region.length && !found) {
      region.charAt(sourceCharacterIndex) match {
        case '{' => depth += 1
        case '}' =>
          depth -= 1
          if (depth == 0) {
            branch = region.substring(open + 1, sourceCharacterIndex)
            after = region.substring(sourceCharacterIndex + 1).trim
            found = true
          }
        case _ =>
      }
      sourceCharacterIndex += 1
    }
    (branch, after)
  }

  /** Interior of the brace block following the first `instanceof DBException` check. */
  private def dbExceptionBranch(region: String): String =
    dbExceptionBranchAndAfter(region)._1

  /** Text immediately after the brace block following the first `instanceof DBException` check. */
  private def afterDbExceptionBranch(region: String): String =
    dbExceptionBranchAndAfter(region)._2

  private def firstCapture(pattern: String, region: String): String = {
    val matcher = Pattern.compile(pattern).matcher(region)
    if (matcher.find()) matcher.group(1) else ""
  }

  private def hasField(fieldType: String, name: String): Boolean =
    Pattern.compile("(?m)^\\s*private\\s+" + Pattern.quote(fieldType) + "\\s+" +
      Pattern.quote(name) + "\\s*;").matcher(source).find()

  // ------------------------------------------------------------------
  // Derived anchors (raw indices; scenarios assert on them)
  // ------------------------------------------------------------------

  private val revalidationCall =
    "TokenGeneratorHandler.getInstance().validateToken(" +
      "MADTokenDefinition.TOKENTYPE_URLTokenUsedAsURL, resetToken, userId)"

  private val initRevalidationCall =
    "TokenGeneratorHandler.getInstance().validateToken(" +
      "MADTokenDefinition.TOKENTYPE_URLTokenUsedAsURL, token,this.userId)"

  /** Request-owned user construction inside Trx.run (no cached MUser.get). */
  private val requestOwnedUserConstruction =
    "new MUser(Env.getCtx(), userId, passwordResetTransactionName)"

  private val revalidationIndex: Int = validateLoginRegion.indexOf(revalidationCall)
  private val helperCallIndex: Int =
    validateLoginRegion.indexOf("changePasswordAndRedeemResetToken")
  private val setPasswordIndex: Int = helperRegion.indexOf("setPassword")
  private val userSaveIndex: Int = helperRegion.indexOf("user.saveEx()")
  private val tryOfIndex: Int = validateLoginRegion.indexOf("Try.of")
  private val trxRunIndex: Int = helperRegion.indexOf("Trx.run(")
  private val isFailureIndex: Int = validateLoginRegion.indexOf("passwordResetTry.isFailure()")

  /** The guard between re-validation and the password-change helper call. */
  private def guardRegion: String =
    substringIfValid(validateLoginRegion, revalidationIndex, helperCallIndex)

  /** The Trx.run lambda body inside the helper (up to the lambda close). */
  private def trxRunRegion: String = {
    val end = if (trxRunIndex >= 0) helperRegion.indexOf("});", trxRunIndex) else -1
    substringIfValid(helperRegion, trxRunIndex, if (end >= 0) end + 3 else end)
  }

  /** The MADToken Query inside Trx.run, up to `.first();`. */
  private def queryRegion: String = between(trxRunRegion, "new Query", ".first();")

  /** The Try failure handling, between Try.of(...) and the isFailure() check. */
  private def tryFailureRegion: String =
    substringIfValid(validateLoginRegion, tryOfIndex, isFailureIndex)

  /** The `if(!tokenValid)` block in init() (up to the outer `} catch`). */
  private def initInvalidBlock: String = {
    val start = initRegion.indexOf("if(!tokenValid)")
    if (start < 0) ""
    else {
      val end = initRegion.indexOf("} catch", start)
      if (end < 0) initRegion.substring(start) else initRegion.substring(start, end)
    }
  }

  private def initBeforeInvalidBlock: String = before(initRegion, "if(!tokenValid)")

  /** The password-mismatch check and its early return, before the password-change helper call. */
  private def passwordMismatchRegion: String =
    between(validateLoginRegion, "txtNewPassword.getValue() != null", "changePasswordAndRedeemResetToken")

  /** The camelCase Trx.run lambda parameter, or "" if the lambda shape is wrong. */
  private def trxParam: String =
    firstCapture("Trx\\.run\\(\\s*([a-z]+(?:[A-Z][a-zA-Z]*)+)\\s*->", helperRegion)

  // ------------------------------------------------------------------
  // S1: re-validation before mutation
  // ------------------------------------------------------------------

  Feature("validateLogin re-validates the reset token before mutating (GHSA-4wpj-qvf7-mmcw, S1)") {

    Scenario("the URL token is re-validated before MUser.get, setPassword and save") {
      Given("the Enter/onOK path reaches validateLogin")
      When("a password change is attempted")
      Then("the stored token is re-validated on the server first")
      mustContain(validateLoginRegion, revalidationCall,
        "validateLogin must re-validate with TokenGeneratorHandler.validateToken(" +
          "TOKENTYPE_URLTokenUsedAsURL, resetToken, userId)")
      mustBeBefore(validateLoginRegion, revalidationCall, "changePasswordAndRedeemResetToken",
        "token re-validation must come before the password-change helper call")
      mustNotContain(validateLoginRegion, "MUser.get",
        "validateLogin must not load the cached user with MUser.get before Trx.run")
      mustContain(trxRunRegion, requestOwnedUserConstruction,
        "the MUser must be constructed request-owned inside Trx.run with the transaction name")
      mustContain(trxRunRegion, "user.setPassword(",
        "token re-validation (before the helper call) must come before setPassword inside the helper")
      mustContain(trxRunRegion, "user.saveEx()",
        "token re-validation (before the helper call) must come before user.saveEx() inside the helper")
      mustContain(window(validateLoginRegion, 0, revalidationIndex), "if (resetToken != null)",
        "re-validation must be skipped only for a null stored token")
    }

    Scenario("an invalid, null, expired or throwing validation returns without changing the password") {
      Given("the token re-validation runs before any mutation")
      When("the stored token is null, invalid, expired or validation throws")
      Then("validateLogin reports Token Not Valid and returns before the password-change helper call")
      assert(revalidationIndex >= 0, "validateLogin must re-validate the token")
      mustBeBefore(validateLoginRegion, "try {", revalidationCall,
        "token re-validation must run inside the single outer try so a validation Exception is handled by the outer catch")
      assert(!guardRegion.isEmpty, "a guard must sit between re-validation and the password-change helper call")
      mustContain(guardRegion, "if (!tokenValid)",
        "validateLogin must guard with the exact check if (!tokenValid)")
      mustContain(guardRegion, "return",
        "validateLogin must return early when the token is invalid")
      mustContain(guardRegion, "\"Token Not Valid\"",
        "an invalid token must set lblMsgToken to Token Not Valid")
      mustNotContain(validateLoginRegion, "!tokenValid &&",
        "validateLogin must not combine the token guard with other conditions (no !tokenValid &&)")
    }
  }

  // ------------------------------------------------------------------
  // S2: init() records token state; message label always attached
  // ------------------------------------------------------------------

  Feature("init() records the token and its validity in instance state (GHSA-4wpj-qvf7-mmcw, S2)") {

    Scenario("the initial token check is stored in instance fields") {
      Given("the panel is initialized from the URL parameters")
      When("init() checks the token")
      Then("the token and its validity are recorded in instance fields")
      assert(hasField("String", "resetToken"),
        "a private String instance field must hold the URL token")
      assert(hasField("boolean", "resetTokenValid"),
        "a private boolean instance field must hold the token validity")
      mustContain(initRegion, initRevalidationCall,
        "init() must still perform its initial token check")
      mustContain(initRegion, "this.resetToken = token;",
        "init() must store the URL token in resetToken")
      mustContain(initRegion, "this.resetTokenValid = tokenValid;",
        "init() must store the token validity in resetTokenValid")
    }

    Scenario("the disabled OK button and Token Not Valid message appear only for an invalid token") {
      Given("the initial token check fails")
      When("init() renders the panel")
      Then("the OK button is disabled and Token Not Valid is shown, and nowhere else in init()")
      assert(countOccurrences(initRegion, "\"Token Not Valid\"") == 1,
        "init() must show Token Not Valid exactly once, only under !tokenValid")
      mustContain(initInvalidBlock, "lblMsgToken.setValue(\"Token Not Valid\")",
        "init() must show Token Not Valid for an invalid token")
      mustContain(initInvalidBlock, "setEnabled(false)",
        "init() must still disable the OK button for an invalid token")
      mustNotContain(initBeforeInvalidBlock, "lblMsgToken.setValue(\"Token Not Valid\")",
        "init() must not set Token Not Valid unconditionally at label creation")
      mustNotContain(initBeforeInvalidBlock, "setEnabled(false)",
        "init() must disable the OK button only under !tokenValid")
    }

    Scenario("the message label is attached exactly once, unconditionally, before the validity check") {
      Given("init() builds the message area")
      When("the initial token check runs")
      Then("lblMsgToken is appended exactly once, before the if(!tokenValid) block, so a later rejection is visible")
      assert(countOccurrences(initRegion, "td.appendChild(lblMsgToken)") == 1,
        "init() must append lblMsgToken exactly once")
      mustBeBefore(initRegion, "td.appendChild(lblMsgToken)", "if(!tokenValid)",
        "init() must attach lblMsgToken before the if(!tokenValid) block, not only inside it")
    }
  }

  // ------------------------------------------------------------------
  // S3: single-use redemption in the same transaction, wrapped in a Try
  // ------------------------------------------------------------------

  Feature("a successful password change invalidates the token (GHSA-4wpj-qvf7-mmcw, S3)") {

    Scenario("the used token is redeemed in the same transaction as the password save, and the validity flag cleared after the Try") {
      Given("the token re-validation passed and the new password is saved")
      When("validateLogin runs the password change in a Trx.run block")
      Then("the MADToken row is expired through the model in the same Trx.run block wrapped in a Try, and the validity flag is cleared after the Try")

      // Password save stays checked and transaction-managed; no manual Trx handling.
      // The user is request-owned: constructed inside Trx.run in the helper,
      // which returns the loaded user, so validateLogin works through a
      // Try<MUser> instead of an AtomicReference holder, never cached via MUser.get.
      mustNotContain(validateLoginRegion, "MUser.get",
        "validateLogin must not load the cached user with MUser.get before the helper")
      mustNotContain(helperRegion, "MUser.get",
        "the helper must not load the cached user with MUser.get")
      mustNotContain(source, "AtomicReference",
        "the AtomicReference holder and its import must be removed")
      mustNotContain(source, "loadedUser",
        "all loadedUser references must be removed")
      mustNotContain(source, "import java.util.concurrent.atomic.AtomicReference;",
        "the AtomicReference import must be removed")
      mustContain(validateLoginRegion,
        "Try<MUser> passwordResetTry = Try.of(() -> changePasswordAndRedeemResetToken(newPassword, resetToken, userId))",
        "validateLogin must assign the helper call to a Try<MUser> passwordResetTry")
      mustContain(helperRegion,
        "private MUser changePasswordAndRedeemResetToken(String newPassword, String resetToken, int userId)",
        "the password change and token redemption must live in a private helper returning MUser")
      mustContain(trxRunRegion, requestOwnedUserConstruction,
        "the MUser must be constructed inside Trx.run with the transaction name")
      mustContain(helperRegion, "return user;",
        "the helper must return the loaded user after Trx.run completes")
      // The System user (AD_User_ID 0) is not loaded by the
      // constructor; like MUser.get, the helper must load() it
      // explicitly inside Trx.run before mutating it.
      mustContain(trxRunRegion, "if (userId == 0 && !user.load(passwordResetTransactionName))",
        "the helper must explicitly load the System user (userId == 0) with user.load(passwordResetTransactionName) inside Trx.run")
      mustBeBefore(trxRunRegion, "userId == 0", "user.setPassword(",
        "the userId == 0 load guard must come before user.setPassword inside Trx.run")
      mustBeBefore(trxRunRegion, "user.load(passwordResetTransactionName)", "user.saveEx()",
        "the userId == 0 load guard must come before user.saveEx() inside Trx.run")
      // TrxRunnable.run returns void, so the transactional instance is
      // captured in a local final holder array and returned after
      // Trx.run; there is no silent post-commit reload.
      mustContain(helperRegion, "final MUser[] savedUserHolder = new MUser[1];",
        "the helper must capture the transactional user in a final MUser[] savedUserHolder")
      mustContain(trxRunRegion, "savedUserHolder[0] = user;",
        "the helper must store the transactional user in savedUserHolder[0] inside Trx.run")
      mustNotContain(helperRegion, "new MUser(Env.getCtx(), userId, null)",
        "the helper must not reload the user with new MUser(Env.getCtx(), userId, null) after Trx.run; a failed reload would clear the ID silently")
      val afterTrxRunIndex = helperRegion.indexOf(")};", trxRunIndex)
      val afterTrxRunRegion = substringIfValid(helperRegion, afterTrxRunIndex + 3, helperRegion.length)
      assert(!afterTrxRunRegion.isEmpty,
        "the helper must have code after Trx.run returning the captured user")
      mustContain(afterTrxRunRegion, "MUser user = savedUserHolder[0];",
        "the helper must return the saved holder instance after Trx.run")
      mustContain(afterTrxRunRegion, "if (user == null || user.get_ID() != userId)",
        "the helper must reject a missing holder instance or a user whose ID is not the requested userId after Trx.run")
      mustContain(afterTrxRunRegion, "throw new AdempiereException(\"User Id or Password invalid!!!\");",
        "the helper must throw AdempiereException when the captured user is missing or has a different ID")
      mustBeBefore(afterTrxRunRegion, "MUser user = savedUserHolder[0];", "return user;",
        "the helper must return the captured savedUserHolder instance, not a reloaded user")
      mustContain(trxRunRegion, "user.saveEx()",
        "the helper must still call user.saveEx()")
      mustNotContain(helperRegion, "user.save();",
        "the password must be saved with user.saveEx() (checked), not the unchecked user.save()")
      mustNotContain(helperRegion, "Trx.createTrxName",
        "the helper must not create the transaction manually with Trx.createTrxName; use Trx.run(...)")
      mustNotContain(helperRegion, "Trx.get(",
        "the helper must not commit or roll back manually with Trx.get(...); Trx.run handles that")
      mustNotContain(helperRegion, ".rollback(true)",
        "the helper must not roll back manually; Trx.run rolls back on any exception")
      mustNotContain(helperRegion, ".commit(true)",
        "the helper must not commit manually; Trx.run commits on success")

      // Redemption goes through the MADToken model, never raw SQL or deletion.
      mustNotContain(helperRegion, "deleteEx",
        "the used token must be invalidated by expiry, not deleted with deleteEx")
      mustNotContain(helperRegion, "executeUpdateEx",
        "the used token must be redeemed through the MADToken model, not a raw DB.executeUpdateEx")
      mustNotContain(helperRegion, "UPDATE AD_Token",
        "the used token must be redeemed through the MADToken model, not a raw UPDATE AD_Token")
      mustNotContain(helperRegion, "DB.",
        "the helper must not use DB directly after the raw-SQL redemption was replaced by the MADToken model")
      mustNotContain(helperRegion, "usedToken.",
        "redemption must use the loaded resetTokenRecord, not a separately saved usedToken")
      mustNotContain(source, "import org.compiere.util.DB;",
        "the DB import must be removed once validateLogin no longer uses DB")
      mustContain(source, "import io.vavr.control.Try;",
        "validateLogin must import io.vavr.control.Try")

      // One Trx.run in the helper, wrapped in validateLogin's Try<MUser>.of(...),
      // with a descriptive lambda parameter.
      mustContain(validateLoginRegion, "Try<MUser> passwordResetTry = Try.of",
        "validateLogin must assign the helper call to a passwordResetTry Try<MUser>.of(...)")
      assert(countOccurrences(helperRegion, "Trx.run(") == 1,
        "password change and token redemption must run in a single Trx.run block")
      mustBeBefore(validateLoginRegion, "Try.of", "changePasswordAndRedeemResetToken",
        "Try.of(...) must wrap the changePasswordAndRedeemResetToken(...) call")
      val param = trxParam
      assert(param.nonEmpty && param != "trxName",
        "Trx.run must use a lambda with a descriptive camelCase transaction parameter (not a bare abbreviation)")
      mustBeBefore(helperRegion, "Trx.run(", "user.set_TrxName(" + param + ")",
        "Trx.run must open before user.set_TrxName(" + param + ")")
      mustBeBefore(trxRunRegion, "user.set_TrxName(" + param + ")", "user.saveEx()",
        "user.set_TrxName(" + param + ") must come before user.saveEx() inside Trx.run")
      mustContain(trxRunRegion, "user.setPassword(",
        "the password change must happen inside the same Trx.run block")

      // The MADToken Query binds the Trx.run transaction and the token/user.
      mustContain(queryRegion, "new Query",
        "redemption must load the MADToken row with a Query")
      mustContain(queryRegion, param,
        "the token Query must use the Trx.run transaction name")
      mustContain(queryRegion, "MADToken.COLUMNNAME_TokenValue",
        "the Query must bind MADToken by TokenValue")
      mustContain(queryRegion, "MADToken.COLUMNNAME_AD_User_ID",
        "the Query must bind MADToken by AD_User_ID")
      mustContain(queryRegion, ".setParameters(resetToken, userId)",
        "the Query must look up the token for the stored resetToken and userId")

      // Expire (single-use) only a present, still-future MADToken row.
      mustContain(trxRunRegion, "resetTokenRecord == null",
        "redemption must throw when the MADToken row is missing")
      mustContain(trxRunRegion, "throw new AdempiereException(\"Token Not Valid\")",
        "redemption must reject a missing or already-expired token with Token Not Valid")
      mustContain(trxRunRegion,
        "resetTokenRecord.getExpireDate() == null || !resetTokenRecord.getExpireDate().after(currentTimestamp)",
        "redemption must reject a MADToken row with no ExpireDate or one that is no longer in the future (single-use)")
      mustContain(trxRunRegion, "resetTokenRecord.setExpireDate(currentTimestamp)",
        "redemption must expire the loaded MADToken row through setExpireDate(currentTimestamp)")
      mustContain(trxRunRegion, "resetTokenRecord.saveEx()",
        "redemption must persist the expired MADToken row through saveEx()")

      // Failures are surfaced by onFailure, and the validity flag clears only after success.
      assert(!tryFailureRegion.isEmpty,
        "a Try failure region must sit between Try.of(...) and the isFailure() check")
      mustContain(tryFailureRegion, ".onFailure(throwable ->",
        "the Try must handle failures with .onFailure(throwable -> ...)")
      mustContain(tryFailureRegion, "instanceof DBException",
        "the Try onFailure must check instanceof DBException so database details do not leak")
      mustBeBefore(tryFailureRegion, "instanceof DBException", "getMessage()",
        "the Try onFailure must check DBException before the first getMessage() so the DBException branch cannot fall through to message display")
      mustBeBefore(tryFailureRegion, "instanceof DBException", "instanceof AdempiereException",
        "the Try onFailure must check DBException before AdempiereException")
      val tryDbExceptionBranch = dbExceptionBranch(tryFailureRegion)
      assert(tryDbExceptionBranch.nonEmpty,
        "the Try onFailure DBException branch must be a brace block following instanceof DBException")
      mustContain(tryDbExceptionBranch, "lblMsgToken.setValue(\"Error\")",
        "the Try onFailure DBException branch must set the label to exactly Error")
      mustNotContain(tryDbExceptionBranch, "getMessage()",
        "the Try onFailure DBException branch must not contain getMessage()")
      assert(afterDbExceptionBranch(tryFailureRegion).startsWith("else"),
        "the Try onFailure DBException branch must be followed by else so it cannot fall through to message display")
      mustContain(source, "import org.adempiere.exceptions.DBException;",
        "validateLogin must import org.adempiere.exceptions.DBException")
      mustContain(tryFailureRegion, "instanceof AdempiereException",
        "the Try onFailure must distinguish AdempiereException failures from generic ones")
      mustContain(tryFailureRegion, "\"SaveError\"",
        "the Try onFailure must fall back to SaveError for an AdempiereException without a message")
      mustContain(tryFailureRegion, "lblMsgToken.setValue(\"Error\")",
        "the Try onFailure must display Error for non-AdempiereException failures")
      mustContain(tryFailureRegion, "lblMsgToken.setValue(",
        "the Try onFailure must display the failure on lblMsgToken")
      mustContain(window(validateLoginRegion, isFailureIndex, 80), "return",
        "validateLogin must return when passwordResetTry.isFailure()")
      val clearedIndex = validateLoginRegion.indexOf("resetTokenValid = false")
      assert(clearedIndex > isFailureIndex,
        "the in-panel token validity flag must be cleared after the Try failure check")
      mustContain(substringIfValid(validateLoginRegion, isFailureIndex, clearedIndex), "return",
        "validateLogin must return on Try failure before clearing resetTokenValid")
      val userCheckIndex = validateLoginRegion.indexOf("user.get_ID() != userId")
      assert(userCheckIndex > isFailureIndex && userCheckIndex < clearedIndex,
        "a missing user must return silently after the isFailure() check and before clearing resetTokenValid")
      mustContain(substringIfValid(validateLoginRegion, isFailureIndex, clearedIndex),
        "MUser user = passwordResetTry.get();",
        "the loaded user must come from passwordResetTry.get()")
      mustContain(substringIfValid(validateLoginRegion, isFailureIndex, clearedIndex),
        "user.get_ID() != userId",
        "validateLogin must return silently when the loaded user is not the requested userId")
      mustBeBefore(validateLoginRegion, "user.get_ID() != userId", "String userName = user.getValue();",
        "the userId check must come before userName is read from the loaded user")
      mustContain(substringIfValid(validateLoginRegion, isFailureIndex, clearedIndex),
        "String userName = user.getValue();",
        "userName must come from the loaded user returned by the helper")
    }
  }

  Feature("validateLogin uses a single outer try/catch for the whole body (GHSA-4wpj-qvf7-mmcw, S3)") {

    Scenario("the whole validateLogin body runs in one try with AdempiereException then generic Exception catches") {
      Given("validateLogin re-validates the token, saves the password and invalidates the token")
      When("any step in the body fails")
      Then("the single outer catch reports the failure instead of propagating it")
      val adempiereCatchIndex = validateLoginRegion.indexOf("catch (AdempiereException")
      assert(adempiereCatchIndex >= 0,
        "validateLogin must have a catch (AdempiereException ...) clause")
      assert(countOccurrences(window(validateLoginRegion, 0, adempiereCatchIndex), "try {") == 1,
        "validateLogin must contain exactly one \"try {\" before the catches for the whole method body")
      val genericCatchIndex = validateLoginRegion.indexOf("catch (Exception e", adempiereCatchIndex + 1)
      assert(genericCatchIndex >= 0 && adempiereCatchIndex < genericCatchIndex,
        "validateLogin must have a generic catch (Exception ...) clause after the AdempiereException catch")
      val adempiereCatchBody = substringIfValid(validateLoginRegion, adempiereCatchIndex, genericCatchIndex)
      mustContain(adempiereCatchBody, "instanceof DBException",
        "the outer AdempiereException catch must check instanceof DBException so database details do not leak")
      mustBeBefore(adempiereCatchBody, "instanceof DBException", "e.getMessage()",
        "the outer AdempiereException catch must check DBException before displaying e.getMessage()")
      mustBeBefore(adempiereCatchBody, "instanceof DBException", "getMessage()",
        "the outer AdempiereException catch must check DBException before the first getMessage() so the DBException branch cannot fall through to message display")
      val outerDbExceptionBranch = dbExceptionBranch(adempiereCatchBody)
      assert(outerDbExceptionBranch.nonEmpty,
        "the outer AdempiereException catch DBException branch must be a brace block following instanceof DBException")
      mustContain(outerDbExceptionBranch, "lblMsgToken.setValue(\"Error\")",
        "the outer AdempiereException catch DBException branch must set the label to exactly Error")
      mustNotContain(outerDbExceptionBranch, "getMessage()",
        "the outer AdempiereException catch DBException branch must not contain getMessage()")
      assert(afterDbExceptionBranch(adempiereCatchBody).startsWith("else"),
        "the outer AdempiereException catch DBException branch must be followed by else so it cannot fall through to message display")
      mustContain(adempiereCatchBody, "lblMsgToken.setValue(\"Error\")",
        "the outer AdempiereException catch must display only Error for a DBException")
      mustContain(source, "import org.adempiere.exceptions.DBException;",
        "validateLogin must import org.adempiere.exceptions.DBException")
      mustContain(adempiereCatchBody, "\"SaveError\"",
        "the AdempiereException catch must fall back to SaveError when there is no message")
      mustContain(adempiereCatchBody, "lblMsgToken.setValue(",
        "the AdempiereException catch must display the failure on lblMsgToken")
      mustContain(adempiereCatchBody, "return",
        "the AdempiereException catch must return instead of propagating")
      val genericCatchBody = after(validateLoginRegion, "catch (Exception e")
      mustContain(genericCatchBody, "lblMsgToken.setValue(\"Error\")",
        "the generic Exception catch must display Error")
      mustContain(genericCatchBody, "return",
        "the generic Exception catch must return instead of propagating")
      mustNotContain(after(validateLoginRegion, "catch (AdempiereException"), ".rollback(true)",
        "the outer catches must not roll back manually; Trx.run rolls back on any exception")
      mustNotContain(after(validateLoginRegion, "catch (AdempiereException"), "Trx.get(",
        "the outer catches must not use Trx.get(...); Trx.run handles commit and rollback")
    }
  }

  // ------------------------------------------------------------------
  // S5: unrelated behaviour preserved
  // ------------------------------------------------------------------

  Feature("unrelated validateLogin behaviour is preserved (GHSA-4wpj-qvf7-mmcw, S5)") {

    Scenario("the password match, BrowserToken and role login flow are unchanged") {
      Given("validateLogin runs its original checks")
      When("the new passwords differ, or the BrowserToken session check runs")
      Then("those behaviours remain as they were, with their early returns")
      mustContain(passwordMismatchRegion, "Password not are equals",
        "the two-passwords-must-match check must remain")
      mustContain(passwordMismatchRegion, "return",
        "the password-mismatch check must return before the password-change helper call")
      mustBeBefore(validateLoginRegion, "Password not are equals", "changePasswordAndRedeemResetToken",
        "the password-mismatch check must come before the password-change helper call")
      mustContain(window(validateLoginRegion, isFailureIndex, 300),
        "user.get_ID() != userId",
        "validateLogin must still return early when the loaded user is not the requested userId")
      mustContain(window(validateLoginRegion, isFailureIndex, 300), "return",
        "validateLogin must return when the loaded user is missing")
      mustContain(window(validateLoginRegion, isFailureIndex, 300),
        "String userName = user.getValue();",
        "userName must come from the loaded user returned by the helper")
      mustContain(validateLoginRegion, "BrowserToken.validateToken",
        "the BrowserToken session check must remain")
      mustContain(validateLoginRegion, "loginOk",
        "the role login flow (loginOk) must remain")
    }
  }
}
