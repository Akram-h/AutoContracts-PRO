/* NFC eID integration for Android only; no credentials or read data are stored. */
(function () {
  let lastRead = null;
  function el(id) { return document.getElementById(id); }
  function status(message) {
    const box = el('nfc-result');
    if (box) box.textContent = message;
  }
  function nativeCall(method, data) {
    const cap = window.Capacitor;
    if (typeof cap?.nativePromise === 'function') return cap.nativePromise('CardScan', method, data);
    if (typeof cap?.Plugins?.CardScan?.[method] === 'function') return cap.Plugins.CardScan[method](data);
    throw new Error('قارئ الهوية الأصلي غير متاح في هذه النسخة');
  }
  window.clearNfcSession = function () {
    lastRead = null;
    ['nfc-doc', 'nfc-birth', 'nfc-expiry'].forEach(id => { if (el(id)) el(id).value = ''; });
    if (el('nfc-consent')) el('nfc-consent').checked = false;
    if (el('nfc-apply')) el('nfc-apply').hidden = true;
    status('تم مسح بيانات القراءة المؤقتة.');
  };
  window.readNationalId = async function (role) {
    const doc = (el('nfc-doc')?.value || '').trim().toUpperCase();
    const birth = (el('nfc-birth')?.value || '').trim();
    const expiry = (el('nfc-expiry')?.value || '').trim();
    const consent = !!el('nfc-consent')?.checked;
    if (!consent) { status('يلزم الحصول على موافقة صاحب البطاقة قبل قراءة الشريحة.'); return; }
    if (!/^[A-Z0-9<]{1,12}$/.test(doc) || !/^\d{6}$/.test(birth) || !/^\d{6}$/.test(expiry)) {
      status('أدخل رقم الوثيقة وتاريخ الميلاد والنفاذ بصيغة YYMMDD (مثال 950320).');
      return;
    }
    const button = el('nfc-apply');
    if (button) button.hidden = true;
    lastRead = null;
    status('قرّب البطاقة الوطنية من خلف الموبايل، وأبقِها ثابتة أثناء القراءة ...');
    try {
      const result = await nativeCall('readId', {
        documentNumber: doc,
        dateOfBirth: birth,
        dateOfExpiry: expiry,
        consent
      });
      if (!el('form')) return;
      lastRead = { role, result };
      status(
        'نجحت القراءة الأولية (' + (result.authentication || '?') + '). الاسم: ' +
        (result.name || 'غير متوفر') + '، رقم الوثيقة: ' +
        (result.documentNumber || 'غير متوفر') +
        '. هذه ليست مصادقة رسمية على أصالة البطاقة. راجع المعلومات قبل اعتمادها.'
      );
      if (button) { button.hidden = false; button.textContent = 'اعتماد المعلومات داخل ' + (role === 'seller' ? 'بيانات البائع' : 'بيانات المشتري'); }
    } catch (error) {
      status(error?.message || 'تعذرت قراءة البيانات، تحقق من المفاتيح وثبات البطاقة');
    }
  };
  window.applyNationalId = function () {
    const form = el('form');
    if (!lastRead || !form) return;
    const { role, result } = lastRead;
    if (!result.name && !result.documentNumber) { status('لا توجد معلومات يمكن نقلها.'); return; }
    if (result.name) form.elements[role].value = result.name;
    if (result.documentNumber) {
      const target = role === 'seller' ? 'sellerID' : 'buyerID';
      if (window.confirm('رقم الوثيقة المقروء: ' + result.documentNumber +
        '\nتأكد أنه الرقم الصحيح المطلوب في خانة رقم الوطنية قبل نسخه.')) {
        form.elements[target].value = result.documentNumber;
      }
    }
    status('نُقلت المعلومات المختارة إلى العقد. راجعها قبل الحفظ.');
    window.clearNfcSession();
    status('نُقلت المعلومات المختارة إلى العقد. راجعها قبل الحفظ.');
  };
})();