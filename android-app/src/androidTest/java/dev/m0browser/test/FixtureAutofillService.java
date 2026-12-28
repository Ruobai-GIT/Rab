package dev.m0browser.test;

import android.app.assist.AssistStructure;
import android.os.Build;
import android.os.CancellationSignal;
import android.service.autofill.AutofillService;
import android.service.autofill.Dataset;
import android.service.autofill.FillCallback;
import android.service.autofill.FillRequest;
import android.service.autofill.FillResponse;
import android.service.autofill.SaveCallback;
import android.service.autofill.SaveInfo;
import android.service.autofill.SaveRequest;
import android.view.View;
import android.view.autofill.AutofillId;
import android.view.autofill.AutofillValue;
import android.widget.RemoteViews;
import java.util.ArrayList;

/** CI-only synthetic provider. Receives two field IDs on our local test page.
 * Never reads field values, never processes save data, and keeps no state. */
public final class FixtureAutofillService extends AutofillService {
    @Override public void onFillRequest(FillRequest request, CancellationSignal signal, FillCallback callback) {
        if (Build.VERSION.SDK_INT != 35 || !Build.DEVICE.startsWith("emu") || request.getFillContexts().isEmpty()) {
            callback.onSuccess(null);
            return;
        }
        AssistStructure form = request.getFillContexts().get(request.getFillContexts().size() - 1).getStructure();
        if (form.getActivityComponent() == null || !"dev.m0browser".equals(form.getActivityComponent().getPackageName())) {
            callback.onSuccess(null);
            return;
        }
        ArrayList<AutofillId> ids = new ArrayList<>();
        for (int i = 0; i < form.getWindowNodeCount(); i++) {
            findFields(form.getWindowNodeAt(i).getRootViewNode(), false, ids);
        }
        if (ids.size() != 2 || signal.isCanceled()) {
            callback.onSuccess(null);
            return;
        }
        RemoteViews row = new RemoteViews(getPackageName(), android.R.layout.simple_list_item_1);
        row.setTextViewText(android.R.id.text1, "Rab synthetic account");
        Dataset data = new Dataset.Builder(row)
            .setValue(ids.get(0), AutofillValue.forText("synthetic"))
            .setValue(ids.get(1), AutofillValue.forText("fixture"))
            .build();
        SaveInfo info = new SaveInfo.Builder(SaveInfo.SAVE_DATA_TYPE_USERNAME | SaveInfo.SAVE_DATA_TYPE_PASSWORD,
            ids.toArray(new AutofillId[0])).setDescription("Rab synthetic login").build();
        callback.onSuccess(new FillResponse.Builder().addDataset(data).setSaveInfo(info).build());
    }

    private static void findFields(AssistStructure.ViewNode node, boolean local, ArrayList<AutofillId> ids) {
        if (node.getWebDomain() != null) {
            local = "appassets.androidplatform.net".equals(node.getWebDomain());
        }
        if (local && node.getAutofillType() == View.AUTOFILL_TYPE_TEXT && node.getAutofillId() != null) {
            ids.add(node.getAutofillId());
        }
        for (int i = 0; i < node.getChildCount(); i++) findFields(node.getChildAt(i), local, ids);
    }

    @Override public void onSaveRequest(SaveRequest request, SaveCallback callback) {
        callback.onSuccess();
    }
}
