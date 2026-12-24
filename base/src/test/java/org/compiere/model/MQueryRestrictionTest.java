package org.compiere.model;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Locale;

import org.junit.jupiter.api.Test;

class MQueryRestrictionTest
{
	@Test
	void qualifiesColumnsInMultipleFunctionExpression()
	{
		MQuery query = new MQuery("C_BPartner");
		query.addRestriction("COALESCE(Name,' ') || ' ' || COALESCE(Name2,' ')", "=", Integer.valueOf(1));
		assertEquals("(COALESCE(C_BPartner.Name,' ') || ' ' || COALESCE(C_BPartner.Name2,' ')=1)", query.getWhereClause(true));
	}

	@Test
	void qualifiesColumnsInNestedFunctionExpression()
	{
		MQuery query = new MQuery("C_BPartner");
		query.addRestriction("REPLACE(INITCAP(Name),'s','X')", "=", Integer.valueOf(1));
		assertEquals("(REPLACE(INITCAP(C_BPartner.Name),'s','X')=1)", query.getWhereClause(true));
	}

	@Test
	void leavesQualifiedExpressionAndStringLiteralsUnchanged()
	{
		MQuery query = new MQuery("C_BPartner");
		query.addRestriction("COALESCE(C_BPartner.Name,'Name') || ' ' || COALESCE(Name2,' ')", "=", Integer.valueOf(1));
		assertEquals("(COALESCE(C_BPartner.Name,'Name') || ' ' || COALESCE(C_BPartner.Name2,' ')=1)", query.getWhereClause(true));
	}

	@Test
	void preservesQualifiedDoubleQuotedIdentifiers()
	{
		MQuery query = new MQuery("C_BPartner");
		query.addRestriction("LOWER(C_BPartner.\"name\")", "=", Integer.valueOf(1));
		assertEquals("(LOWER(C_BPartner.\"name\")=1)", query.getWhereClause(true));
	}

	@Test
	void qualifiesDoubleQuotedIdentifiersWithEscapedQuotes()
	{
		MQuery query = new MQuery("C_BPartner");
		query.addRestriction("LOWER(\"weird\"\"name\")", "=", Integer.valueOf(1));
		assertEquals("(LOWER(C_BPartner.\"weird\"\"name\")=1)", query.getWhereClause(true));
	}

	@Test
	void preservesNumericLiteralsWithExponents()
	{
		MQuery query = new MQuery("C_Invoice");
		query.addRestriction("GrandTotal / 1e3", "=", Integer.valueOf(1));
		assertEquals("(C_Invoice.GrandTotal / 1e3=1)", query.getWhereClause(true));
		query = new MQuery("C_Invoice");
		query.addRestriction("GrandTotal * 1.5e-2", "=", Integer.valueOf(1));
		assertEquals("(C_Invoice.GrandTotal * 1.5e-2=1)", query.getWhereClause(true));
	}

	@Test
	void preservesQualifiersSeparatedByWhitespace()
	{
		MQuery query = new MQuery("C_BPartner");
		query.addRestriction("COALESCE(C_BPartner. Name,'')", "=", Integer.valueOf(1));
		assertEquals("(COALESCE(C_BPartner. Name,'')=1)", query.getWhereClause(true));
		query = new MQuery("C_BPartner");
		query.addRestriction("C_BPartner.AD_User_ID:: integer", "=", Integer.valueOf(1));
		assertEquals("(C_BPartner.AD_User_ID:: integer=1)", query.getWhereClause(true));
	}

	@Test
	void preservesCastTargetType()
	{
		MQuery query = new MQuery("C_BPartner");
		query.addRestriction("CAST(C_BPartner.AD_User_ID AS integer)", "=", Integer.valueOf(1));
		assertEquals("(CAST(C_BPartner.AD_User_ID AS integer)=1)", query.getWhereClause(true));
	}

	@Test
	void leavesSubqueryExpressionUnchanged()
	{
		MQuery query = new MQuery("M_MovementLine");
		query.addRestriction("(SELECT Value FROM M_Product p WHERE p.M_Product_ID=M_MovementLine.M_Product_ID)", "=", Integer.valueOf(1));
		assertEquals("((SELECT Value FROM M_Product p WHERE p.M_Product_ID=M_MovementLine.M_Product_ID)=1)", query.getWhereClause(true));
	}

	@Test
	void usesRootLocaleForKeywords()
	{
		Locale previous = Locale.getDefault();
		try
		{
			Locale.setDefault(new Locale("tr", "TR"));
			MQuery query = new MQuery("C_BPartner");
			query.addRestriction("Name like 'A%'", "=", Integer.valueOf(1));
			assertEquals("(C_BPartner.Name like 'A%'=1)", query.getWhereClause(true));
		}
		finally
		{
			Locale.setDefault(previous);
		}
	}

	@Test
	void preservesExtractField()
	{
		MQuery query = new MQuery("C_BPartner");
		query.addRestriction("EXTRACT(YEAR FROM C_BPartner.Created)", "=", Integer.valueOf(1));
		assertEquals("(EXTRACT(YEAR FROM C_BPartner.Created)=1)", query.getWhereClause(true));
		query = new MQuery("C_BPartner");
		query.addRestriction("EXTRACT(MONTH FROM Name)", "=", Integer.valueOf(1));
		assertEquals("(EXTRACT(MONTH FROM C_BPartner.Name)=1)", query.getWhereClause(true));
	}

	@Test
	void preservesTypedLiterals()
	{
		MQuery query = new MQuery("C_Invoice");
		query.addRestriction("COALESCE(DateInvoiced, DATE '2020-01-01')", "=", Integer.valueOf(1));
		assertEquals("(COALESCE(C_Invoice.DateInvoiced, DATE '2020-01-01')=1)", query.getWhereClause(true));
		query = new MQuery("C_Invoice");
		query.addRestriction("COALESCE(DateInvoiced, TIMESTAMP '2020-01-01 00:00:00')", "=", Integer.valueOf(1));
		assertEquals("(COALESCE(C_Invoice.DateInvoiced, TIMESTAMP '2020-01-01 00:00:00')=1)", query.getWhereClause(true));
	}

	@Test
	void copiesSqlCommentsBeforeScanningQuotedText()
	{
		MQuery query = new MQuery("C_BPartner");
		query.addRestriction("/* it's */ Name || 'x'", "=", Integer.valueOf(1));
		assertEquals("(/* it's */ C_BPartner.Name || 'x'=1)", query.getWhereClause(true));
		query = new MQuery("C_BPartner");
		query.addRestriction("-- it's\nName || 'x'", "=", Integer.valueOf(1));
		assertEquals("(-- it's\nC_BPartner.Name || 'x'=1)", query.getWhereClause(true));
	}

	@Test
	void preservesQuotedCastTargetType()
	{
		MQuery query = new MQuery("C_BPartner");
		query.addRestriction("CAST(C_BPartner.AD_User_ID AS \"int4\")", "=", Integer.valueOf(1));
		assertEquals("(CAST(C_BPartner.AD_User_ID AS \"int4\")=1)", query.getWhereClause(true));
	}

	@Test
	void preservesCompletePostgresCastType()
	{
		MQuery query = new MQuery("C_Invoice");
		query.addRestriction("GrandTotal::double precision", "=", Integer.valueOf(1));
		assertEquals("(C_Invoice.GrandTotal::double precision=1)", query.getWhereClause(true));
		query = new MQuery("C_Invoice");
		query.addRestriction("GrandTotal::double precision + TaxAmt", "=", Integer.valueOf(1));
		assertEquals("(C_Invoice.GrandTotal::double precision + C_Invoice.TaxAmt=1)", query.getWhereClause(true));
		query = new MQuery("C_Invoice");
		query.addRestriction("DateInvoiced::timestamp with time zone", "=", Integer.valueOf(1));
		assertEquals("(C_Invoice.DateInvoiced::timestamp with time zone=1)", query.getWhereClause(true));
	}

	@Test
	void treatsCommentsAsWhitespaceDuringTokenClassification()
	{
		MQuery query = new MQuery("C_BPartner");
		query.addRestriction("LOWER(C_BPartner./*note*/Name)", "=", Integer.valueOf(1));
		assertEquals("(LOWER(C_BPartner./*note*/Name)=1)", query.getWhereClause(true));
		query = new MQuery("C_BPartner");
		query.addRestriction("LOWER(C_BPartner. -- note\nName)", "=", Integer.valueOf(1));
		assertEquals("(LOWER(C_BPartner. -- note\nName)=1)", query.getWhereClause(true));
		query = new MQuery("C_Invoice");
		query.addRestriction("COALESCE(DateInvoiced, DATE /*note*/ '2020-01-01')", "=", Integer.valueOf(1));
		assertEquals("(COALESCE(C_Invoice.DateInvoiced, DATE /*note*/ '2020-01-01')=1)", query.getWhereClause(true));
		query = new MQuery("C_Invoice");
		query.addRestriction("GrandTotal::double /*note*/ precision + TaxAmt", "=", Integer.valueOf(1));
		assertEquals("(C_Invoice.GrandTotal::double /*note*/ precision + C_Invoice.TaxAmt=1)", query.getWhereClause(true));
		query = new MQuery("C_BPartner");
		query.addRestriction("CAST /*note*/ (C_BPartner.AD_User_ID AS integer)", "=", Integer.valueOf(1));
		assertEquals("(CAST /*note*/ (C_BPartner.AD_User_ID AS integer)=1)", query.getWhereClause(true));
	}

	@Test
	void preservesEscapedQuotesInEStrings()
	{
		MQuery query = new MQuery("C_BPartner");
		query.addRestriction("E'it\\'s' || Name", "=", Integer.valueOf(1));
		assertEquals("(E'it\\'s' || C_BPartner.Name=1)", query.getWhereClause(true));
	}

	@Test
	void preservesQualifiersAcrossLineBreaksInsideBlockComments()
	{
		MQuery query = new MQuery("C_BPartner");
		query.addRestriction("LOWER(/*\n--*/ C_BPartner.Name)", "=", Integer.valueOf(1));
		assertEquals("(LOWER(/*\n--*/ C_BPartner.Name)=1)", query.getWhereClause(true));
		query = new MQuery("C_BPartner");
		query.addRestriction("LOWER(/*\n--*/ C_BPartner.\"name\")", "=", Integer.valueOf(1));
		assertEquals("(LOWER(/*\n--*/ C_BPartner.\"name\")=1)", query.getWhereClause(true));
	}

	@Test
	void skipsCommentsWhenScanningCastTypeModifiers()
	{
		MQuery query = new MQuery("C_Invoice");
		query.addRestriction("COALESCE(GrandTotal::numeric(/* ( */10,2), TaxAmt)", "=", Integer.valueOf(1));
		assertEquals("(COALESCE(C_Invoice.GrandTotal::numeric(/* ( */10,2), C_Invoice.TaxAmt)=1)", query.getWhereClause(true));
	}

	@Test
	void preservesCollateAndTimeZoneClauses()
	{
		MQuery query = new MQuery("C_BPartner");
		query.addRestriction("Name COLLATE \"C\"", "=", Integer.valueOf(1));
		assertEquals("(C_BPartner.Name COLLATE \"C\"=1)", query.getWhereClause(true));
		query = new MQuery("C_BPartner");
		query.addRestriction("COALESCE(Name,'') COLLATE \"C\"", "=", Integer.valueOf(1));
		assertEquals("(COALESCE(C_BPartner.Name,'') COLLATE \"C\"=1)", query.getWhereClause(true));
		query = new MQuery("C_BPartner");
		query.addRestriction("COALESCE(Name,'') COLLATE pg_catalog.\"C\"", "=", Integer.valueOf(1));
		assertEquals("(COALESCE(C_BPartner.Name,'') COLLATE pg_catalog.\"C\"=1)", query.getWhereClause(true));
		query = new MQuery("C_BPartner");
		query.addRestriction("Created AT TIME ZONE 'UTC'", "=", Integer.valueOf(1));
		assertEquals("(C_BPartner.Created AT TIME ZONE 'UTC'=1)", query.getWhereClause(true));
		query = new MQuery("C_BPartner");
		query.addRestriction("Created AT TIME ZONE 'UTC' || Name", "=", Integer.valueOf(1));
		assertEquals("(C_BPartner.Created AT TIME ZONE 'UTC' || C_BPartner.Name=1)", query.getWhereClause(true));
		query = new MQuery("C_BPartner");
		query.addRestriction("Zone", "=", Integer.valueOf(1));
		assertEquals("(C_BPartner.Zone=1)", query.getWhereClause(true));
	}
}
