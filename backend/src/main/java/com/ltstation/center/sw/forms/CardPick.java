package com.ltstation.center.sw.forms;

import com.ltstation.center.legacy.Conv;
import com.ltstation.center.sw.core.WorkOrderData;
import com.ltstation.center.sw.form.SwForm;
import com.ltstation.center.sw.form.SwWindow;
import java.util.List;
import java.util.Map;

/**
 * CardPick(Q) : plusieurs cartes finissent par les chiffres saisis ; l'utilisateur choisit la bonne
 * (double-clic ou « Choisir »). Renvoie OK avec ASN dans le résultat.
 */
@SwWindow("CardPick")
public class CardPick extends SwForm {

    public void CardPick_Load() {
        String q = argStr("Q");
        Title("Cartes finissant par " + q);
        try {
            List<Map<String, Object>> cards = WorkOrderData.searchCards(q);
            c("InfoLabel").Text(cards.size() + " cartes finissent par « " + q + " » : choisissez la bonne.");
            g("CardView").RowsClear();
            for (Map<String, Object> r : cards) {
                g("CardView").RowsAdd(r.get("asn"), r.get("kind"), WorkOrderData.str(r.get("holder")), WorkOrderData.str(r.get("vehicle")),
                    WorkOrderData.str(r.get("work_order_no")));
            }
        } catch (RuntimeException ex) {
            MessageBox(ex.getMessage());
        }
    }

    public void CardView_CellDoubleClick() {
        PickBtn_Click();
    }

    public void PickBtn_Click() {
        int i = g("CardView").CurrentRowIndex();
        if (i < 0 || i >= g("CardView").RowCount()) {
            MessageBox("Choisissez d'abord une carte dans la liste");
            return;
        }
        result.put("ASN", Conv.toStr(g("CardView").Cell(i, "ASN")));
        Close("OK");
    }

    public void CloseBtn_Click() {
        Close();
    }
}
