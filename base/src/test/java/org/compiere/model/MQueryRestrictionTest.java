package org.compiere.model;

import static org.junit.jupiter.api.Assertions.assertEquals;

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
}
