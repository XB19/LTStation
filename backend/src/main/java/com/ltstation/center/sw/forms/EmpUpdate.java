package com.ltstation.center.sw.forms;

import com.ltstation.center.legacy.Conv;
import com.ltstation.center.legacy.Row;
import com.ltstation.center.legacy.Wire;
import com.ltstation.center.sw.core.BaseFunction;
import com.ltstation.center.sw.core.BaseFunction.CustomerRespone;
import com.ltstation.center.sw.core.IniInfo;
import com.ltstation.center.sw.core.SW;
import com.ltstation.center.sw.form.Profil;
import com.ltstation.center.sw.form.SwForm;
import com.ltstation.center.sw.form.SwWindow;
import java.util.List;

/** EmpUpdate(id) : modification d'un employé sur Center, puis rechargement des employés de la station. */
@SwWindow("EmpUpdate")
public class EmpUpdate extends SwForm {

    private int sID;

    @Override
    protected void init() {
        GetStation();
        sID = argInt("ID");
    }

    public void EmpUpdate_Load() {
        try {
            Row e = db().first("Employees", "{EmployeeID} = :id", p("id", sID));
            boolean general = Profil.currentIsGeneral();
            if (e != null && !general && Profil.adminProfile(e.get("StationType"))) {
                MessageBox(Profil.ONLY_GENERAL + " : modification d'un compte administrateur");
                Close();
                return;
            }
            c("Authority").DataSource(Profil.assignable(db().list("AuthorityMess")), "Name", "User_IDMess");
            if (!general) {
                // L'accès au Center n'est donné ou retiré que par l'administrateur général
                c("CenterLogin").Enabled(false);
            }
            if (e != null) {
                c("EmpID").Text(e.str("EmployeeID"));
                c("StationSelect").SelectedIndex(0);
                c("PersonName").Text(e.get("Name"));
                c("LoginName").Text(e.get("Memo1"));
                c("Password").Text(e.get("Memo2"));
                c("Authority").SelectedValue(Conv.toInt(e.get("StationType")));
                c("CenterLogin").Checked(e.b("CenterLogin"));
            }
            c("DeleteButton").Text("Supprimer");
        } catch (RuntimeException ignored) {
            // comme l'original
        }
    }

    private void GetStation() {
        try {
            c("StationSelect").ItemsClear();
            List<Row> list = db().list("Stations");
            if (list.isEmpty()) {
                throw new IllegalStateException(L("UnvalidatedRequest"));
            }
            c("StationSelect").DataSource(list, "Name", "Code");
        } catch (RuntimeException ex) {
            MessageBox(ex.getMessage());
            Close();
        }
    }

    public void SaveButton_Click() {
        try {
            if (c("StationSelect").Text().isEmpty() || c("PersonName").Text().isEmpty() || c("LoginName").Text().isEmpty() || c("Password").Text().isEmpty()) {
                throw new IllegalStateException(L("InformationLoss"));
            }
            Row e = db().first("Employees", "{EmployeeID} = :id", p("id", Conv.toInt(c("EmpID").Text())));
            boolean general = Profil.currentIsGeneral();
            if (e != null && !general && (Profil.adminProfile(e.get("StationType")) || Profil.adminProfile(c("Authority").SelectedValue()))) {
                throw new IllegalStateException(Profil.ONLY_GENERAL + " : comptes administrateurs");
            }
            if (e != null) {
                Row obj = SW.dto().make("CenterEmployees", "EmployeeID", e.get("EmployeeID"), "StationID", IniInfo.StationID, "PostCode",
                    Conv.toStr(c("Authority").SelectedValue()), "Address", c("LoginName").Text(), "Name", c("PersonName").Text(), "Memo",
                    c("Password").Text(), "CenterLogin", general && c("CenterLogin").Checked(), "KeepCenterLogin", !general);
                CustomerRespone r = BaseFunction.HttpPost(IniInfo.Center + "ServerDeal/CreateEmployee", Wire.json(obj));
                if (!r.Result()) {
                    throw new IllegalStateException(BaseFunction.DecryptByAES(r.Mess()));
                }
                MessageBox(L("OperateSuccess"));
                DowLoadEmp();
                Close("OK");
            } else {
                Close();
            }
        } catch (RuntimeException ex) {
            MessageBox(ex.getMessage());
        }
    }

    /**
     * Suppression d'un employé : désactivé sur Center (l'historique reste), puis employés de la station rechargés.
     * Jamais le compte connecté ni le dernier administrateur général ; les administrateurs par l'administrateur général seulement.
     */
    public void DeleteButton_Click() {
        try {
            Row e = db().first("Employees", "{EmployeeID} = :id", p("id", Conv.toInt(c("EmpID").Text())));
            if (e == null) {
                Close();
                return;
            }
            if (Profil.current() != Profil.Mode.COMPLET) {
                throw new IllegalStateException("Suppression réservée aux administrateurs");
            }
            if (e.i("EmployeeID") == IniInfo.LoginID) {
                throw new IllegalStateException("Impossible de supprimer le compte actuellement connecté");
            }
            if (Profil.adminProfile(e.get("StationType")) && !Profil.currentIsGeneral()) {
                throw new IllegalStateException(Profil.ONLY_GENERAL + " : suppression d'un compte administrateur");
            }
            Row prof = Profil.profile(e.get("StationType"));
            if (prof != null && Profil.isGeneral(prof.s("AuthorityContent"))) {
                long generals = db().list("Employees").stream().filter(x -> {
                    Row a = Profil.profile(x.get("StationType"));
                    return a != null && Profil.isGeneral(a.s("AuthorityContent"));
                }).count();
                if (generals <= 1) {
                    throw new IllegalStateException("Impossible de supprimer le dernier administrateur général");
                }
            }
            if (!Confirm("Supprimer le compte « " + e.str("Name") + " » (" + e.str("Memo1") + ") ?\n"
                + "Il ne pourra plus se connecter ; l'historique de ses opérations est conservé.")) {
                return;
            }
            Row obj = Row.of("EmployeeID", e.get("EmployeeID"), "StationID", e.get("StationID"));
            CustomerRespone r = BaseFunction.HttpPost(IniInfo.Center + "ServerDeal/DeleteEmployee", Wire.json(obj));
            if (!r.Result()) {
                throw new IllegalStateException(BaseFunction.DecryptByAES(r.Mess()));
            }
            DowLoadEmp();
            MessageBox("Compte supprimé");
            Close("OK");
        } catch (RuntimeException ex) {
            MessageBox(ex.getMessage());
        }
    }

    /** Employés de la station rechargés depuis Center (100 par appel). */
    private void DowLoadEmp() {
        var tx = db().begin();
        try {
            Row customerParam = SW.dto().make("CustomerParam", "Code", IniInfo.Code, "Start", 0);
            CustomerRespone r = BaseFunction.HttpPost(IniInfo.Center + "ServerDeal/GetEmployee", Wire.json(customerParam));
            int num = 0;
            if (r.Result()) {
                db().delete("Employees", null, null);
                while (num < r.TotalCount()) {
                    for (Row item : Wire.parseRows(BaseFunction.DecryptByAES(r.Mess()))) {
                        db().insert("Employees", Row.of("StationID", item.get("StationID"), "EmployeeID", item.i("EmployeeID"), "Code", item.str("CodeInner"),
                            "Name", item.get("Name"), "Memo1", item.get("Address"), "Memo2", "".equals(item.str("Memo")) ? "654789" : item.get("Memo"),
                            "StationType", item.get("PostCode"), "CertifyKey", item.get("CertifyKey"), "Birthday", item.get("Birthday"), "Status", "0",
                            "Gender", item.str("GenderID")));
                    }
                    num += 100;
                    if (num > r.TotalCount()) {
                        break;
                    }
                    customerParam.put("Start", customerParam.i("Start") + 100);
                    r = BaseFunction.HttpPost(IniInfo.Center + "ServerDeal/GetEmployee", Wire.json(customerParam));
                }
            }
            tx.commit();
        } catch (RuntimeException e) {
            tx.rollback();
        }
    }
}
