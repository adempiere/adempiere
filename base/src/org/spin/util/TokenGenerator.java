/******************************************************************************
 * Product: Adempiere ERP & CRM Smart Business Solution                       *
 * This program is free software; you can redistribute it and/or modify it    *
 * under the terms version 2 of the GNU General Public License as published   *
 * by the Free Software Foundation. This program is distributed in the hope   *
 * that it will be useful, but WITHOUT ANY WARRANTY; without even the implied *
 * warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.           *
 * See the GNU General Public License for more details.                       *
 * You should have received a copy of the GNU General Public License along    *
 * with this program; if not, write to the Free Software Foundation, Inc.,    *
 * 59 Temple Place, Suite 330, Boston, MA 02111-1307 USA.                     *
 * For the text or an alternative of this public license, you may reach us    *
 * Copyright (C) 2003-2015 E.R.P. Consultores y Asociados, C.A.               *
 * All Rights Reserved.                                                       *
 * Contributor(s): Yamel Senih www.erpya.com                                  *
 *****************************************************************************/
package org.spin.util;

import java.math.BigDecimal;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.util.Objects;
import java.util.Optional;

import org.adempiere.exceptions.AdempiereException;
import org.compiere.model.Query;
import org.compiere.util.Env;
import org.spin.model.MADToken;
import org.spin.model.MADTokenDefinition;
/**
 * @author Raul Muñoz, rMunoz@erpya.com, ERPCyA http://www.erpya.com
 * @author Yamel Senih, ySenih@erpya.com, ERPCyA http://www.erpya.com
 *		<a href="https://github.com/adempiere/adempiere/issues/1446">
 * 		@see FR [ 1446 ] Smart Browse for Deposit from cash</a>
 *
 */
public class TokenGenerator implements ITokenGenerator {


    protected static SecureRandom random = new SecureRandom();
    
    private String token;
    private MADToken passReset;
    
    public TokenGenerator() {
    	//	
    }
	
    @Override
	public String generateToken(String tokenType, int userId) {
	    long longToken = Math.abs( random.nextLong());
        String random = Long.toString( longToken, 16);
        token = random + userId;
        passReset = new MADToken(Env.getCtx(), 0, null);
        passReset.setTokenType(tokenType);
        if(passReset.getAD_TokenDefinition_ID() <= 0) {
        	throw new AdempiereException("@AD_TokenDefinition_ID@ @NotFound@");
        }
        MADTokenDefinition definition = MADTokenDefinition.getById(Env.getCtx(), passReset.getAD_TokenDefinition_ID(), null);
        if(definition.isHasExpireDate()) {
        	BigDecimal expirationTime = Optional.ofNullable(definition.getExpirationTime()).orElse(new BigDecimal(5 * 60 * 1000));
        	passReset.setExpireDate(new Timestamp(System.currentTimeMillis() + expirationTime.longValue()));
        }
        //	
        passReset.setTokenValue(token);
        passReset.setAD_User_ID(userId);
        passReset.saveEx();
        return token;
	}

	
	/**
	 * Validate Token.
	 * <p>
	 * This method only checks the token: it does not consume the token.
	 * Consumption (invalidating the token after a successful use) is
	 * the caller's responsibility.
	 * @param tokenType
	 * @param token
	 * @param userId
	 * @return
	 */
	@Override
	public boolean validateToken(String tokenType, String token, int userId) {
		MADToken passReset = new
				Query(Env.getCtx(), MADToken.Table_Name, MADToken.COLUMNNAME_TokenValue + " = ? AND " + MADToken.COLUMNNAME_AD_User_ID + " = ?", null)
				.setParameters(token, userId).first();
		Timestamp current = new Timestamp(System.currentTimeMillis());
		if(passReset == null) {
			return false;
		}
		//	MADToken stores the token type only via AD_TokenDefinition_ID
		MADTokenDefinition definition = MADTokenDefinition.getById(Env.getCtx(), passReset.getAD_TokenDefinition_ID(), null);
		String storedTokenType = definition == null ? null : definition.getTokenType();
		if(Objects.equals(storedTokenType, tokenType)
				&& passReset.getExpireDate() != null && passReset.getExpireDate().after(current)) {
			return true;
		} else {
			return false;
		}
	}
	
	@Override
	public MADToken getToken() {
		return passReset;
	}
	
	@Override
	public String getTokenValue() {
		return token;
	}
}
