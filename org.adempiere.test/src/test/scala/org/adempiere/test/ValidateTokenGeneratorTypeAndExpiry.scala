package org.adempiere.test

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Paths}

import org.scalatest.featurespec.AnyFeatureSpec
import org.scalatest.GivenWhenThen

/**
 * Regression guard for GHSA-4wpj-qvf7-mmcw follow-up: TokenGenerator
 * security hardening.
 *
 * generateToken() overwrote the requested token type with
 * MADTokenDefinition.TOKENTYPE_ThirdPartyAccess, so tokens generated
 * for URL password reset were stored under the wrong type.
 * validateToken() took no token type at all, so a token of any type
 * matched, and it dereferenced ExpireDate without a null check
 * (passReset.getExpireDate().compareTo(current)), throwing a
 * NullPointerException for tokens without an expiry date.
 *
 * The guard reads the TokenGenerator (and interface/handler) Java
 * source, following the source-guard pattern of
 * ValidateNewPassPanelResetToken, and pins the post-fix state:
 * generateToken keeps the requested tokenType, validateToken is
 * type-aware and null-safe (tokenType equality via Objects.equals
 * and a null-guarded ExpireDate check), the ITokenGenerator contract
 * and TokenGeneratorHandler forward the token type, and validateToken
 * does not consume the token (consumption is the caller's
 * responsibility). It runs without a database or a ZK session.
 */
class ValidateTokenGeneratorTypeAndExpiry extends AnyFeatureSpec with GivenWhenThen {

  private val tokenGeneratorSource =
    "base/src/org/spin/util/TokenGenerator.java"
  private val tokenGeneratorInterfaceSource =
    "base/src/org/spin/util/ITokenGenerator.java"
  private val tokenGeneratorHandlerSource =
    "base/src/org/spin/util/TokenGeneratorHandler.java"

  /** The forked test JVM may start from any working directory (repo root
   * or subproject), so resolve the sources relative to the repo root. */
  private def repoRoot(): java.nio.file.Path = {
    var dir = Paths.get("").toAbsolutePath()
    while (dir != null) {
      if (Files.exists(dir.resolve(tokenGeneratorSource)))
        return dir
      dir = dir.getParent()
    }
    fail("repo root containing " + tokenGeneratorSource + " not found")
  }

  private val source: String =
    Files.readString(repoRoot().resolve(tokenGeneratorSource), StandardCharsets.UTF_8)
  private val interfaceSource: String =
    Files.readString(repoRoot().resolve(tokenGeneratorInterfaceSource), StandardCharsets.UTF_8)
  private val handlerSource: String =
    Files.readString(repoRoot().resolve(tokenGeneratorHandlerSource), StandardCharsets.UTF_8)

  // ------------------------------------------------------------------
  // Method regions, extracted once
  // ------------------------------------------------------------------

  /** Text from startMarker (inclusive) up to endMarker (exclusive). */
  private def regionOf(sourceText: String, startMarker: String, endMarker: String): String = {
    val start = sourceText.indexOf(startMarker)
    assert(start >= 0, startMarker + " not found")
    val end = sourceText.indexOf(endMarker, start + 1)
    assert(end >= 0, endMarker + " not found after " + startMarker)
    sourceText.substring(start, end)
  }

  private val generateTokenRegion: String = regionOf(
    source,
    "public String generateToken(String tokenType, int userId)",
    "public boolean validateToken")

  private val validateTokenRegion: String = regionOf(
    source,
    "public boolean validateToken",
    "public MADToken getToken()")

  /** The Javadoc/comment block immediately preceding validateToken. */
  private def validateTokenDoc: String = {
    val start = source.indexOf("public boolean validateToken")
    if (start < 0) ""
    else source.substring(math.max(0, start - 600), start)
  }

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

  // ------------------------------------------------------------------
  // generateToken: the requested token type is kept
  // ------------------------------------------------------------------

  Feature("generateToken stores the requested token type (GHSA-4wpj-qvf7-mmcw follow-up)") {

    Scenario("the requested tokenType is kept and never overwritten with ThirdPartyAccess") {
      Given("a token is generated for a requested token type")
      When("generateToken assigns the token type")
      Then("only the requested tokenType is stored, with no forced ThirdPartyAccess assignment")
      mustContain(generateTokenRegion, "passReset.setTokenType(tokenType);",
        "generateToken must store the requested tokenType")
      mustNotContain(generateTokenRegion,
        "passReset.setTokenType(MADTokenDefinition.TOKENTYPE_ThirdPartyAccess);",
        "generateToken must not force TOKENTYPE_ThirdPartyAccess over the requested tokenType")
      // Nothing after the requested-type assignment may override it.
      val afterRequestedType =
        generateTokenRegion.substring(generateTokenRegion.indexOf("passReset.setTokenType(tokenType);"))
      mustNotContain(afterRequestedType,
        "passReset.setTokenType(MADTokenDefinition.TOKENTYPE_ThirdPartyAccess);",
        "no forced TOKENTYPE_ThirdPartyAccess assignment may appear after setTokenType(tokenType)")
      mustBeBefore(generateTokenRegion, "passReset.setTokenType(tokenType);", "passReset.saveEx();",
        "the requested tokenType must be assigned before the token is saved")
    }
  }

  // ------------------------------------------------------------------
  // validateToken: type-aware and null-safe
  // ------------------------------------------------------------------

  Feature("validateToken is type-aware and null-safe (GHSA-4wpj-qvf7-mmcw follow-up)") {

    Scenario("the ITokenGenerator contract and handler forward the token type") {
      Given("TokenGeneratorHandler.validateToken already receives a token type")
      When("it dispatches through getTokenGenerator(tokenType)")
      Then("the ITokenGenerator contract and handler pass the token type through")
      mustContain(interfaceSource,
        "public boolean validateToken(String tokenType, String token, int userId);",
        "ITokenGenerator.validateToken must take the token type")
      mustContain(handlerSource,
        "getTokenGenerator(tokenType).validateToken(tokenType, token, userId)",
        "TokenGeneratorHandler.validateToken must forward tokenType to the generator")
      mustContain(validateTokenRegion,
        "public boolean validateToken(String tokenType, String token, int userId)",
        "TokenGenerator.validateToken must take the token type")
    }

    Scenario("validation requires the token type and a future, non-null ExpireDate") {
      Given("a token row is loaded by TokenValue and AD_User_ID")
      When("validateToken checks the loaded row")
      Then("it requires the token type to match and ExpireDate to be non-null and in the future")
      // MADToken has no getTokenType(): the stored type is resolved
      // through AD_TokenDefinition_ID, null-safely.
      mustContain(validateTokenRegion,
        "MADTokenDefinition.getById(Env.getCtx(), passReset.getAD_TokenDefinition_ID(), null)",
        "validateToken must resolve the stored token type through AD_TokenDefinition_ID")
      mustContain(validateTokenRegion, "definition == null ? null : definition.getTokenType()",
        "validateToken must resolve the stored token type null-safely")
      mustContain(validateTokenRegion, "Objects.equals(storedTokenType, tokenType)",
        "validateToken must require token-type equality null-safely via Objects.equals")
      mustContain(validateTokenRegion,
        "passReset.getExpireDate() != null && passReset.getExpireDate().after(current)",
        "validateToken must require a non-null ExpireDate in the future, null-guarded before use")
      mustBeBefore(validateTokenRegion, "Objects.equals(storedTokenType, tokenType)",
        "passReset.getExpireDate() != null && passReset.getExpireDate().after(current)",
        "the token-type check must be part of the same validity condition as the expiry check")
    }

    Scenario("validation never dereferences ExpireDate with compareTo without a null guard") {
      Given("a token row may have a null ExpireDate")
      When("validateToken checks expiry")
      Then("it uses no unguarded .getExpireDate().compareTo call")
      mustNotContain(validateTokenRegion, ".getExpireDate().compareTo",
        "validateToken must not call .getExpireDate().compareTo, which dereferences ExpireDate without a null guard")
    }

    Scenario("validateToken does not consume the token") {
      Given("validateToken only checks a token")
      When("validation succeeds or fails")
      Then("the token row is left unchanged and consumption stays the caller's responsibility")
      mustContain(validateTokenDoc, "does not consume",
        "validateToken must document that it does not consume the token")
      mustContain(validateTokenDoc, "caller",
        "validateToken must document that consumption is the caller's responsibility")
      mustNotContain(validateTokenRegion, "setExpireDate",
        "validateToken must not consume the token by expiring it")
      mustNotContain(validateTokenRegion, "saveEx",
        "validateToken must not consume the token by saving changes to it")
      mustNotContain(validateTokenRegion, "deleteEx",
        "validateToken must not consume the token by deleting it")
    }
  }
}
