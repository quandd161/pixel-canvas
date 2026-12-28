'use strict';

// Only people who paint are asked, and only when the server wants a pass. The pixel waits meanwhile, see
// onRejected in app.js.

const CAPTCHA_SCRIPT = 'https://challenges.cloudflare.com/turnstile/v0/api.js?render=explicit';

let captchaScript = null;
let captchaWidget = null;

function loadCaptchaScript() {
  captchaScript ??= new Promise((resolve, reject) => {
    const script = document.createElement('script');
    script.src = CAPTCHA_SCRIPT;
    script.onload = resolve;
    script.onerror = () => {
      captchaScript = null; // try again next time
      script.remove();
      reject(new Error('captcha script'));
    };
    document.head.append(script);
  });
  return captchaScript;
}

async function askForCaptcha(siteKey) {
  if ($('captcha').open) return;
  $('captcha-text').textContent = 'Xác nhận bạn không phải bot để tô ô này.';
  $('captcha').showModal();
  try {
    await loadCaptchaScript();
  } catch {
    $('captcha-text').textContent = 'Không tải được phần kiểm tra. Hãy tắt trình chặn quảng cáo rồi thử lại.';
    return;
  }
  if (!$('captcha').open || captchaWidget !== null) return; // closed in the meantime
  captchaWidget = turnstile.render('#captcha-widget', {
    sitekey: siteKey,
    language: 'vi',
    theme: 'light',
    callback: exchangeCaptcha,
    'error-callback': () => { $('captcha-text').textContent = 'Chưa kiểm tra được, đang thử lại…'; },
  });
}

async function exchangeCaptcha(token) {
  const widget = captchaWidget;
  let status = 0; // no answer
  try {
    const response = await fetch('/api/captcha', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ uid: userId(), token }),
    });
    status = response.status;
    if (response.ok) localStorage.setItem('pass', (await response.json()).pass);
  } catch (error) {
    console.error(error);
  }
  if (widget !== captchaWidget) return; // closed in the meantime
  if (status === 200) {
    closeCaptcha();
    sendAfterCaptcha();
    return;
  }
  $('captcha-text').textContent = status === 403 ? 'Kiểm tra không thành công, hãy thử lại.'
    : 'Chưa kiểm tra được, sẽ thử lại sau vài giây.';
  // Each token works only once.
  setTimeout(() => { if (widget === captchaWidget) turnstile.reset(widget); }, status === 403 ? 0 : 5000);
}

function closeCaptcha() {
  if (captchaWidget !== null) turnstile.remove(captchaWidget);
  captchaWidget = null;
  $('captcha').close();
}

function cancelCaptcha() {
  closeCaptcha();
  forgetUnconfirmed();
}

$('captcha-cancel').onclick = cancelCaptcha;
$('captcha').addEventListener('cancel', (event) => { // the Escape key
  event.preventDefault();
  cancelCaptcha();
});
