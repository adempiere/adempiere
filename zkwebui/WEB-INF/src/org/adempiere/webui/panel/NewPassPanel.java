/******************************************************************************
 * Product: Posterita Ajax UI 												  *
 * Copyright (C) 2007 Posterita Ltd.  All Rights Reserved.                    *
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
 * Posterita Ltd., 3, Draper Avenue, Quatre Bornes, Mauritius                 *
 * or via info@posterita.org or http://www.posterita.org/                     *
 *                                                                            *
 * Contributors:                                                              *
 * - Heng Sin Low                                                             *
 *                                                                            *
 * Sponsors:                                                                  *
 * - Idalica Corporation                                                      *
 *****************************************************************************/

package org.adempiere.webui.panel;

import java.sql.Timestamp;
import java.util.Properties;
import io.vavr.control.Try;

import org.adempiere.webui.LayoutUtils;
import org.adempiere.webui.apps.AEnv;
import org.adempiere.webui.component.ConfirmPanel;
import org.adempiere.webui.component.Label;
import org.adempiere.webui.component.Textbox;
import org.adempiere.webui.component.Window;
import org.adempiere.webui.theme.ITheme;
import org.adempiere.webui.theme.ThemeManager;
import org.adempiere.exceptions.AdempiereException;
import org.adempiere.webui.util.BrowserToken;
import org.adempiere.webui.util.UserPreference;
import org.adempiere.webui.window.LoginWindow;
import org.compiere.model.MSession;
import org.compiere.model.MUser;
import org.compiere.model.Query;
import org.adempiere.exceptions.DBException;
import org.compiere.util.Env;
import org.compiere.util.KeyNamePair;
import org.compiere.util.Language;
import org.compiere.util.Login;
import org.compiere.util.Msg;
import org.compiere.util.Trx;
import org.spin.model.MADToken;
import org.spin.model.MADTokenDefinition;
import org.spin.util.TokenGeneratorHandler;
import org.zkoss.lang.Strings;
import org.zkoss.util.Locales;
import org.zkoss.zhtml.Div;
import org.zkoss.zhtml.Table;
import org.zkoss.zhtml.Td;
import org.zkoss.zhtml.Tr;
import org.zkoss.zk.au.out.AuFocus;
import org.zkoss.zk.au.out.AuScript;
import org.zkoss.zk.fn.ZkFns;
import org.zkoss.zk.ui.Executions;
import org.zkoss.zk.ui.Session;
import org.zkoss.zk.ui.WrongValueException;
import org.zkoss.zk.ui.event.Event;
import org.zkoss.zk.ui.event.EventListener;
import org.zkoss.zk.ui.util.Clients;
import org.zkoss.zul.Image;

/**
 * Panel for establish new password
 * @author Raul Muñoz, rMunoz@erpya.com , http://www.erpya.com
 * <li> FR [ 1769 ] Add option to restore the password from the login
 * @see https://github.com/adempiere/adempiere/issues/1699
 */
public class NewPassPanel extends Window implements EventListener
{
	/**
	 * 
	 */
	private static final long serialVersionUID = -3168413471330471782L;

    /** Properties  */
    private Properties 		ctx;
    /** Label New Password  	*/
    private Label 			lblPassword;
    /** Label Repeat Password   */
    private Label 			lblRepeatPassword;
    /** Label Msg Token		  	*/
    private Label 			lblMsgToken;
    /** TextBox New Password  	*/
    private Textbox			txtNewPassword;
    /** TextBox Repeat Password */
    private Textbox			txtRepeatPassword;
    /** Login Widow 			*/
    private LoginWindow 	wndLogin;
    /** AD_User_ID				*/
    private int 			userId;
    /** URL reset token captured in init() */
    private String 			resetToken;
    /** Whether the URL reset token was valid when init() ran; re-checked in validateLogin() */
    private boolean 		resetTokenValid;

    public NewPassPanel(Properties ctx, LoginWindow loginWindow)
    {
        this.ctx = ctx;
        this.wndLogin = loginWindow;
        initComponents();
        init();
        this.setId("NewPassPanel");

        AuFocus auf = new AuFocus(txtNewPassword);
        Clients.response(auf);

        BrowserToken.load(this.getUuid());
    }

    private void init()
    {
    	Div div = new Div();
    	div.setSclass(ITheme.LOGIN_BOX_HEADER_CLASS);
    	Label label = new Label("Login");
    	label.setSclass(ITheme.LOGIN_BOX_HEADER_TXT_CLASS);
    	div.appendChild(label);
    	this.appendChild(div);

    	ConfirmPanel pnlButtons = new ConfirmPanel(false);
    	 
    	Table table = new Table();
    	table.setId("grdLogin");
    	table.setDynamicProperty("cellpadding", "0");
    	table.setDynamicProperty("cellspacing", "5");
    	table.setSclass(ITheme.LOGIN_BOX_BODY_CLASS);

    	this.appendChild(table);

    	Tr tr = new Tr();
    	table.appendChild(tr);
    	Td td = new Td();
    	td.setSclass(ITheme.LOGIN_BOX_HEADER_LOGO_CLASS);
    	tr.appendChild(td);
    	td.setDynamicProperty("colspan", "2");
    	Image image = new Image();
        image.setSrc(ThemeManager.getLargeLogo());
        td.appendChild(image);

        try {
    		lblMsgToken = new Label();
			lblMsgToken.setId("lblMsgToken");
			lblMsgToken.setStyle("Color:red; text-align:center;");
			String token = Executions.getCurrent().getParameter("token");
	 		String userId = Executions.getCurrent().getParameter("userId");
	    	if(userId != null) {
	    		this.userId = Integer.parseInt(userId); 
	    	}
	    	 
			this.resetToken = token;
			boolean tokenValid = false;
			if (token != null) {
				try {
					tokenValid = TokenGeneratorHandler.getInstance().validateToken(MADTokenDefinition.TOKENTYPE_URLTokenUsedAsURL, token,this.userId);
				} catch (Exception e) {
					tokenValid = false;
				}
			}
			this.resetTokenValid = tokenValid;
			tr = new Tr();
			tr.setId("Message");
			table.appendChild(tr);
			td = new Td();
		    	td.setDynamicProperty("colspan", "2");
			tr.appendChild(td);
			td.appendChild(lblMsgToken);
			if(!tokenValid) {
				lblMsgToken.setValue("Token Not Valid");
				pnlButtons.getButton(ConfirmPanel.A_OK).setEnabled(false);
			}
        
    	} catch (Exception e) {
			e.printStackTrace();
		}

    	tr = new Tr();
        tr.setId("rowPassword");
        table.appendChild(tr);
    	td = new Td();
    	tr.appendChild(td);
    	td.setSclass(ITheme.LOGIN_LABEL_CLASS);
    	td.appendChild(lblPassword);
    	td = new Td();
    	td.setSclass(ITheme.LOGIN_FIELD_CLASS);
    	tr.appendChild(td);
    	td.appendChild(txtNewPassword);
    	

    	tr = new Tr();
        tr.setId("rowRepeatPassword");
        table.appendChild(tr);
    	td = new Td();
    	tr.appendChild(td);
    	td.setSclass(ITheme.LOGIN_LABEL_CLASS);
    	td.appendChild(lblRepeatPassword);
    	td = new Td();
    	td.setSclass(ITheme.LOGIN_FIELD_CLASS);
    	tr.appendChild(td);
    	td.appendChild(txtRepeatPassword);
    	
    	tr = new Tr();
        table.appendChild(tr);
        td = new Td();
      	tr.appendChild(td);
      	td.appendChild(new Label(""));
      	td = new Td();
      	tr.appendChild(td);
      	td.appendChild(new Label(""));
      	
        tr = new Tr();
        table.appendChild(tr);
        td = new Td();
    	tr.appendChild(td);
    	td.appendChild(new Label(""));
    	td = new Td();
    	tr.appendChild(td);
    	td.appendChild(new Label(""));
    	

    	div = new Div();
    	div.setSclass(ITheme.LOGIN_BOX_FOOTER_CLASS);
       
        pnlButtons.addActionListener(this);
        LayoutUtils.addSclass(ITheme.LOGIN_BOX_FOOTER_PANEL_CLASS, pnlButtons);
        pnlButtons.setWidth(null);
        pnlButtons.getButton(ConfirmPanel.A_OK).setSclass(ITheme.LOGIN_BUTTON_CLASS);
        div.appendChild(pnlButtons);
        this.appendChild(div);

       
    }

    private void initComponents() {
	        lblPassword = new Label();
	        lblPassword.setId("lblPassword");
	        lblPassword.setValue("New Password");

	        lblRepeatPassword = new Label();
	        lblRepeatPassword.setId("lblRepeatPassword");
	        lblRepeatPassword.setValue("Repeat New Password");
	    	
	        txtNewPassword = new Textbox();
	        txtNewPassword.setId("txtPassword");
	        txtNewPassword.setType("password");
	        txtNewPassword.setCols(25);
	        txtNewPassword.setWidth("200px");

	        txtRepeatPassword = new Textbox();
	        txtRepeatPassword.setId("txtRepeatPassword");
	        txtRepeatPassword.setType("password");
	        txtRepeatPassword.setCols(25);
	        txtRepeatPassword.setWidth("200px");
    
   }

    public void onEvent(Event event)
    {
        if (event.getTarget().getId().equals(ConfirmPanel.A_OK)) {

            validateLogin();
        }
       
       
        //
    }

	private Language findLanguage(String langName) {
		Language tmp = Language.getLanguage(langName);
    	Language language = new Language(tmp.getName(), tmp.getAD_Language(), tmp.getLocale(), tmp.isDecimalPoint(),
    			tmp.getDateFormat().toPattern(), tmp.getMediaSize());
    	Env.verifyLanguage(ctx, language);
    	Env.setContext(ctx, Env.LANGUAGE, language.getAD_Language());
    	Env.setContext(ctx, AEnv.LOCALE, language.getLocale().toString());
		return language;
	}
    /**
     *  validates password when is change
     *
    **/
    public void validateLogin()
    {
        try {
        // Re-validate the URL reset token on the server before any
        // password mutation: the init() check is only a UI hint.
        boolean tokenValid = false;
        if (resetToken != null) {
            tokenValid = TokenGeneratorHandler.getInstance().validateToken(MADTokenDefinition.TOKENTYPE_URLTokenUsedAsURL, resetToken, userId);
        }
        if (!tokenValid) {
            lblMsgToken.setValue("Token Not Valid");
            return;
        }

    	if(txtNewPassword.getValue() != null && !txtNewPassword.getValue().equals(txtRepeatPassword.getValue())) {
    		lblMsgToken.setValue("Password not are equals");
    		return;
    	}
		
        Login login = new Login(ctx);
        String newPassword = txtNewPassword.getValue();
        // The user is request-owned: the helper constructs it inside
        // Trx.run with the transaction name and returns the loaded
        // user, so the Try yields it for the post-Try BrowserToken /
        // role-login flow. Do not load the cached user before the
        // helper and mutate that cached instance instead.
        // The Try owns display of password-change / token-redemption
        // failures only; the outer try/catch still guards the rest of
        // validateLogin (re-validation, password match, BrowserToken
        // and role login). On failure, return before clearing the
        // validity flag or continuing to the login flow.
        Try<MUser> passwordResetTry = Try.of(() -> changePasswordAndRedeemResetToken(newPassword, resetToken, userId)).onFailure(throwable -> {
            if (throwable instanceof DBException) {
                lblMsgToken.setValue("Error");
            } else if (throwable instanceof AdempiereException) {
                String message = throwable.getMessage();
                lblMsgToken.setValue(message != null && !message.isEmpty() ? message : "SaveError");
            } else {
                lblMsgToken.setValue("Error");
            }
        });
        if (passwordResetTry.isFailure())
            return;
        MUser user = passwordResetTry.get();
        if (user.get_ID() != userId)
            return;
        String userName = user.getValue();
        resetTokenValid = false;
        String userPassword = newPassword;

        //check is token
        String token = (String) txtNewPassword.getAttribute("user.token.hash");
        if (token != null && token.equals(userPassword))
        {
        	userPassword = "";
        	int AD_Session_ID = (Integer)txtNewPassword.getAttribute("user.token.sid");
        	MSession session = new MSession(Env.getCtx(), AD_Session_ID, null);
        	if (session.get_ID() == AD_Session_ID)
        	{
        		if (BrowserToken.validateToken(session, user, token))
        		{
        			userPassword = user.getPassword();
        		}
        	}
        }

        KeyNamePair rolesKNPairs[] = login.getRoles(userName, userPassword);
        if(rolesKNPairs == null || rolesKNPairs.length == 0)
            throw new WrongValueException("User Id or Password invalid!!!");

        else
        {
        	String langName = null;
        		langName = Language.getBaseLanguage().getName();
        	Language language = findLanguage(langName);

            wndLogin.setPassReset(true);
            wndLogin.loginOk(userName, userPassword);
            Env.setContext(ctx, UserPreference.LANGUAGE_NAME, language.getName()); // Elaine 2009/02/06

            Locales.setThreadLocal(language.getLocale());

            Clients.response("zkLocaleJavaScript", new AuScript(null, ZkFns.outLocaleJavaScript()));
            String timeoutText = getUpdateTimeoutTextScript();
            if (!Strings.isEmpty(timeoutText))
            	Clients.response("zkLocaleJavaScript2", new AuScript(null, timeoutText));
        }

		// This temporary validation code is added to check the reported bug
		// [ adempiere-ZK Web Client-2832968 ] User context lost?
		// https://sourceforge.net/tracker/?func=detail&atid=955896&aid=2832968&group_id=176962
		// it's harmless, if there is no bug then this must never fail
        Session currSess = Executions.getCurrent().getDesktop().getSession();
        currSess.setAttribute("Check_AD_User_ID", Env.getAD_User_ID(ctx));
		// End of temporary code for [ adempiere-ZK Web Client-2832968 ] User context lost?
        }
    catch (AdempiereException e)
    {
        if (e instanceof DBException)
        {
            lblMsgToken.setValue("Error");
        }
        else
        {
            lblMsgToken.setValue(e.getMessage() != null && !e.getMessage().isEmpty()
                    ? e.getMessage() : "SaveError");
        }
        return;
    }
    catch (Exception e)
    {
        lblMsgToken.setValue("Error");
        return;
    }
    }

	private String getUpdateTimeoutTextScript() {
		String msg = Msg.getMsg(Env.getCtx(), "SessionTimeoutText");
		if (msg == null || msg.equals("SessionTimeoutText")) {
			return null;
		}
		msg = Strings.escape(msg, "\"");
		String s = "adempiere.store.set(\"zkTimeoutText\", \"" + msg + "\")";
		return s;
	}

	/**
	 * Changes the password and redeems the single-use reset token in a
	 * single transaction, returning the loaded user.
	 *
	 * The user is request-owned: it is constructed inside Trx.run with
	 * the transaction name. TrxRunnable.run returns void, so the
	 * transactional instance cannot escape the lambda directly; it is
	 * captured in a local final holder array and returned after
	 * Trx.run commits, so a failed post-commit reload can no longer
	 * clear the ID silently.
	 */
	private MUser changePasswordAndRedeemResetToken(String newPassword, String resetToken, int userId)
	{
		// TrxRunnable.run returns void, so capture the transactional
		// user in this local final holder array for return after commit.
		final MUser[] savedUserHolder = new MUser[1];
		Trx.run(passwordResetTransactionName -> {
			MUser user = new MUser(Env.getCtx(), userId, passwordResetTransactionName);
			// The constructor does not load the System user (AD_User_ID
			// 0); load it explicitly in this transaction.
			if (userId == 0 && !user.load(passwordResetTransactionName))
				throw new AdempiereException("User Id or Password invalid!!!");
			user.set_TrxName(passwordResetTransactionName);
			user.setPassword(newPassword);
			user.saveEx();
			// Redeem the single-use reset token in the same transaction
			// as the password change, through the MADToken model:
			// check the loaded row's ExpireDate, then expire it and
			// saveEx() (keeping the row as audit evidence; AD_Token
			// has no IsActive column). This replaces the conditional
			// UPDATE: the model check-then-save relies on this single
			// transaction to serialize the password change and token
			// consumption atomically, so a stale validity check now
			// rolls the whole transaction back instead of consuming a
			// dead token. If the row is missing or already expired /
			// consumed, throw so Trx.run rolls everything back and
			// the password is not changed.
			MADToken resetTokenRecord = new Query(Env.getCtx(), MADToken.Table_Name,
					MADToken.COLUMNNAME_TokenValue + " = ? AND " + MADToken.COLUMNNAME_AD_User_ID + " = ?", passwordResetTransactionName)
				.setParameters(resetToken, userId).first();
			if (resetTokenRecord == null)
				throw new AdempiereException("Token Not Valid");
			Timestamp currentTimestamp = new Timestamp(System.currentTimeMillis());
			if (resetTokenRecord.getExpireDate() == null || !resetTokenRecord.getExpireDate().after(currentTimestamp))
				throw new AdempiereException("Token Not Valid");
			resetTokenRecord.setExpireDate(currentTimestamp);
			resetTokenRecord.saveEx();
			savedUserHolder[0] = user;
		});
		MUser user = savedUserHolder[0];
		if (user == null || user.get_ID() != userId)
			throw new AdempiereException("User Id or Password invalid!!!");
		return user;
	}

	public String getTypedPassword()
	{
		if (txtNewPassword != null)
			return txtNewPassword.getValue();

		return null;
	}

	public void setTypedPassword(String passwod)
	{
		if (txtNewPassword != null)
			txtNewPassword.setValue(passwod);
	}
	
	
}
