package com.ltstation.center.sw.forms;

import com.ltstation.center.legacy.Row;
import com.ltstation.center.legacy.Wire;
import com.ltstation.center.sw.core.BaseFunction;
import com.ltstation.center.sw.core.BaseFunction.CustomerRespone;
import com.ltstation.center.sw.core.IniInfo;
import com.ltstation.center.sw.form.SwForm;
import com.ltstation.center.sw.form.SwWindow;

/**
 * ChangeMyPassword : l'employé connecté change lui-même son mot de passe de connexion (tous profils).
 * Le mot de passe actuel est exigé ; Center (ServerDeal/ChangeEmployeePassword) le vérifie et l'enregistre,
 * puis la copie locale de l'employé est mise à jour.
 */
@SwWindow("ChangeMyPassword")
public class ChangeMyPassword extends SwForm {

    static final int MIN_LENGTH = 6;

    public void CancelButton_Click() {
        Close();
    }

    public void SaveButton_Click() {
        try {
            String old = c("OldPwd").Text();
            String pw = c("NewPwd").Text();
            String confirm = c("ConfirmPwd").Text();
            Row me = db().first("Employees", "{EmployeeID} = :id", p("id", IniInfo.LoginID));
            if (me == null || IniInfo.LoginID == 0) {
                throw new IllegalStateException("Aucun employé connecté");
            }
            if (old.isEmpty() || pw.isEmpty() || confirm.isEmpty()) {
                throw new IllegalStateException("Renseignez les trois champs");
            }
            if (!old.equals(me.str("Memo2"))) {
                throw new IllegalStateException("Mot de passe actuel incorrect");
            }
            if (!pw.equals(confirm)) {
                throw new IllegalStateException("La confirmation ne correspond pas au nouveau mot de passe");
            }
            if (pw.length() < MIN_LENGTH || pw.length() > 50) {
                throw new IllegalStateException("Le nouveau mot de passe doit faire de " + MIN_LENGTH + " à 50 caractères");
            }
            if (pw.equals(old)) {
                throw new IllegalStateException("Le nouveau mot de passe doit être différent de l'actuel");
            }
            if (pw.chars().anyMatch(Character::isWhitespace)) {
                throw new IllegalStateException("Le mot de passe ne doit pas contenir d'espace");
            }
            Row obj = Row.of("EmployeeID", me.get("EmployeeID"), "StationID", me.get("StationID"), "OldPassword", old, "NewPassword", pw);
            CustomerRespone r = BaseFunction.HttpPost(IniInfo.Center + "ServerDeal/ChangeEmployeePassword", Wire.json(obj));
            if (!r.Result()) {
                throw new IllegalStateException(BaseFunction.DecryptByAES(r.Mess()));
            }
            // Copie locale (table sans clé primaire déclarée) : mise à jour directe par numéro d'employé
            db().exec(db().sql("Employees", "UPDATE [Employees] SET {Memo2} = :p WHERE {EmployeeID} = :id"), p("p", pw, "id", me.get("EmployeeID")));
            IniInfo.LoginPassword = pw;
            MessageBox("Mot de passe modifié. Utilisez le nouveau mot de passe à la prochaine connexion.");
            Close("OK");
        } catch (RuntimeException ex) {
            MessageBox(ex.getMessage());
        }
    }
}
