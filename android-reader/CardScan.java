package com.akram.autocontracts;

import android.nfc.NfcAdapter;
import android.nfc.Tag;
import android.nfc.tech.IsoDep;
import android.os.Handler;
import android.os.Looper;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import net.sf.scuba.smartcards.CardService;
import org.jmrtd.BACKey;
import org.jmrtd.PassportService;
import org.jmrtd.lds.CardAccessFile;
import org.jmrtd.lds.PACEInfo;
import org.jmrtd.lds.SecurityInfo;
import org.jmrtd.lds.icao.DG1File;
import org.jmrtd.lds.icao.DG11File;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Standalone Capacitor adaptation of the ICAO eMRTD reading method described by
 * NI-Reader (https://github.com/imadradhi/NI-Reader).
 * Uses the separately published JMRTD/SCUBA libraries, not NI-Reader source.
 * No data is logged, sent to a server, or persisted by this plugin.
 * A successful BAC/PACE exchange is not proof of document authenticity.
 */
@CapacitorPlugin(name = "CardScan")
public class CardScan extends Plugin {
  private final Handler main = new Handler(Looper.getMainLooper());
  private final ExecutorService worker = Executors.newSingleThreadExecutor();
  private PluginCall pending;
  private NfcAdapter adapter;

  private interface TagProcessor { void handle(Tag tag); }

  private void begin(PluginCall call, TagProcessor processor) {
    getActivity().runOnUiThread(() -> {
      adapter = NfcAdapter.getDefaultAdapter(getActivity());
      if (adapter == null) { call.reject("هذا الجهاز لا يدعم NFC"); return; }
      if (!adapter.isEnabled()) { call.reject("فعّل NFC من إعدادات الموبايل"); return; }
      if (pending != null) { call.reject("هناك عملية قراءة جارية"); return; }
      pending = call;
      try {
        adapter.enableReaderMode(getActivity(), tag -> {
          if (pending != call) return;
          worker.execute(() -> processor.handle(tag));
        }, NfcAdapter.FLAG_READER_NFC_A | NfcAdapter.FLAG_READER_NFC_B |
           NfcAdapter.FLAG_READER_NFC_F | NfcAdapter.FLAG_READER_NFC_V |
           NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK, null);
        main.postDelayed(() -> {
          if (pending == call) finish(call, null, "انتهت مهلة القراءة، أعد تقريب البطاقة");
        }, 45000);
      } catch (Exception e) {
        finish(call, null, "تعذر تفعيل قارئ NFC");
      }
    });
  }

  private void finish(PluginCall call, JSObject result, String error) {
    main.post(() -> {
      if (pending != call) return;
      pending = null;
      try { if (adapter != null) adapter.disableReaderMode(getActivity()); } catch (Exception ignored) {}
      if (error != null) call.reject(error);
      else call.resolve(result);
    });
  }

  @PluginMethod
  public void scan(PluginCall call) {
    begin(call, tag -> {
      JSObject result = new JSObject();
      result.put("technologies", String.join(", ", tag.getTechList()));
      finish(call, result, null);
    });
  }

  /**
   * An explicit, user-initiated read using the document's printed access keys.
   * The three key values are kept in memory only while the read is active.
   */
  @PluginMethod
  public void readId(PluginCall call) {
    if (!call.getBoolean("consent", false)) {
      call.reject("تحتاج موافقة صاحب البطاقة على القراءة"); return;
    }
    String document = call.getString("documentNumber", "").trim().toUpperCase(java.util.Locale.ROOT);
    String birth = call.getString("dateOfBirth", "").trim();
    String expiry = call.getString("dateOfExpiry", "").trim();
    if (!document.matches("[A-Z0-9<]{1,12}") ||
        !birth.matches("[0-9]{6}") || !expiry.matches("[0-9]{6}")) {
      call.reject("أدخل رقم الوثيقة وتاريخ الميلاد والنفاذ بصيغة YYMMDD"); return;
    }
    final String docKey = document.length() < 9
       ? String.format(java.util.Locale.ROOT, "%-9s", document).replace(' ', '<')
       : document;
    begin(call, tag -> {
      IsoDep iso = IsoDep.get(tag);
      if (iso == null) {
        finish(call, null, "الشريحة لا تدعم IsoDep"); return;
      }
      PassportService service = null;
      try {
        iso.setTimeout(15000);
        CardService cardService = CardService.getInstance(iso);
        service = new PassportService(cardService, PassportService.NORMAL_MAX_TRANCEIVE_LENGTH,
            PassportService.DEFAULT_MAX_BLOCKSIZE, false, false);
        service.open();
        BACKey key = new BACKey(docKey, birth, expiry);
        boolean pace = false;
        String paceFailure = "";
        try {
          CardAccessFile cardAccess = new CardAccessFile(
              service.getInputStream(PassportService.EF_CARD_ACCESS));
          for (SecurityInfo si : cardAccess.getSecurityInfos()) {
            if (!(si instanceof PACEInfo)) continue;
            PACEInfo info = (PACEInfo) si;
            try {
              service.doPACE(key, info.getObjectIdentifier(),
                  PACEInfo.toParameterSpec(info.getParameterId()), null);
              pace = true;
              break;
            } catch (Exception e) { paceFailure = "PACE"; }
          }
        } catch (Exception e) {
          paceFailure = "PACE";
        }
        service.sendSelectApplet(pace);
        if (!pace) {
          try { service.doBAC(key); }
          catch (Exception e) {
            finish(call, null, "تعذرت المصادقة BAC/PACE. تحقق من رقم الوثيقة والتاريخين، أو ربما البطاقة تستخدم نظام حماية مختلف");
            return;
          }
        }
        DG1File dg1 = new DG1File(service.getInputStream(PassportService.EF_DG1));
        String number = safe(dg1.getMRZInfo().getDocumentNumber()).replace("<", "").trim();
        String englishName = (
            safe(dg1.getMRZInfo().getSecondaryIdentifier()) + " " +
            safe(dg1.getMRZInfo().getPrimaryIdentifier())
        ).replace("<", " ").replaceAll("\\s+", " ").trim();
        String arabicName = "";
        try {
          DG11File dg11 = new DG11File(service.getInputStream(PassportService.EF_DG11));
          arabicName = safe(dg11.getNameOfHolder()).replace("<", " ").trim();
        } catch (Exception ignored) { /* DG11 may not be present or accessible */ }

        JSObject data = new JSObject();
        data.put("documentNumber", number);
        data.put("name", arabicName.isEmpty() ? englishName : arabicName);
        data.put("nameLatin", englishName);
        data.put("birthYYMMDD", safe(dg1.getMRZInfo().getDateOfBirth()));
        data.put("authentication", pace ? "PACE" : "BAC");
        data.put("documentSignatureVerified", false);
        data.put("note", "القراءة الأولية ليست تحققاً رسمياً من أصالة البطاقة؛ راجع المعلومات قبل اعتمادها");
        finish(call, data, null);
      } catch (Exception e) {
        finish(call, null, "لم تُقرأ بيانات الشريحة. تأكد من ثبات البطاقة ومفاتيح الوصول وصلاحية بروتوكول ICAO");
      } finally {
        try { if (service != null) service.close(); } catch (Exception ignored) {}
        try { if (iso.isConnected()) iso.close(); } catch (Exception ignored) {}
      }
    });
  }

  private static String safe(String value) { return value == null ? "" : value; }

  @Override
  protected void handleOnPause() {
    if (pending != null) {
      PluginCall call = pending;
      finish(call, null, "أُلغيت القراءة عند مغادرة التطبيق");
    }
  }

  @Override
  protected void handleOnDestroy() {
    worker.shutdownNow();
  }
}
