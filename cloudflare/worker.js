const htmlTemplate = "<!doctype html>\n<html lang=\"en\" class=\"dark\" data-palette=\"lavender\">\n<head>\n  <meta charset=\"utf-8\">\n  <meta name=\"viewport\" content=\"width=device-width, initial-scale=1, viewport-fit=cover\">\n  <meta name=\"theme-color\" content=\"#090A0D\">\n  <meta name=\"description\" content=\"Securely reset your SoundPrint account password on the official SoundPrint website.\">\n  <meta name=\"referrer\" content=\"no-referrer\">\n  <title>Reset password · SoundPrint</title>\n  <link rel=\"preconnect\" href=\"https://fonts.googleapis.com\">\n  <link rel=\"preconnect\" href=\"https://fonts.gstatic.com\" crossorigin>\n  <link rel=\"stylesheet\" href=\"https://fonts.googleapis.com/css2?family=Inter+Tight:wght@400;500;600;700&display=swap\">\n  <style>\n    :root {\n      color-scheme: dark;\n      --background: #090A0D;\n      --foreground: #F5F5F6;\n      --surface: #14141B;\n      --surface-2: #211E2B;\n      --primary: #C4B5FD;\n      --primary-foreground: #171321;\n      --muted: #A5A5B2;\n      --border: #2A2933;\n      --danger: #F0A5A5;\n      --radius: 18px;\n      font-family: \"Inter Tight\", ui-sans-serif, system-ui, sans-serif;\n      color: var(--foreground);\n      background: var(--background);\n      font-synthesis: none;\n      text-rendering: optimizeLegibility;\n      -webkit-font-smoothing: antialiased;\n      -moz-osx-font-smoothing: grayscale;\n    }\n    * { box-sizing: border-box; }\n    html, body { min-height: 100%; margin: 0; }\n    body {\n      min-height: 100vh;\n      min-height: 100svh;\n      background: var(--background);\n      color: var(--foreground);\n      font-family: inherit;\n      -webkit-tap-highlight-color: transparent;\n    }\n    a, button, input { font: inherit; }\n    a { color: inherit; }\n    .shell {\n      width: min(100% - 40px, 420px);\n      min-height: 100vh;\n      min-height: 100svh;\n      margin: 0 auto;\n      display: flex;\n      flex-direction: column;\n      padding: max(22px, env(safe-area-inset-top)) 0 max(24px, env(safe-area-inset-bottom));\n    }\n    .topbar {\n      display: flex;\n      align-items: center;\n      justify-content: space-between;\n      min-height: 42px;\n      margin-bottom: clamp(48px, 12vh, 104px);\n    }\n    .back-link {\n      display: inline-flex;\n      align-items: center;\n      gap: 8px;\n      color: var(--muted);\n      text-decoration: none;\n      font-size: 14px;\n      font-weight: 500;\n      transition: color 150ms ease;\n    }\n    .back-link:hover, .back-link:focus-visible { color: var(--primary); }\n    .back-link:focus-visible, .text-link:focus-visible, .button:focus-visible, input:focus-visible, .show-password:focus-visible {\n      outline: 2px solid var(--primary);\n      outline-offset: 4px;\n    }\n    .back-link svg { width: 17px; height: 17px; }\n    .brand {\n      display: flex;\n      align-items: center;\n      justify-content: center;\n      gap: 11px;\n      margin: 0 auto 28px;\n    }\n    .brand-logo {\n      display: block;\n      width: 44px;\n      height: 44px;\n      object-fit: contain;\n      border-radius: 13px;\n    }\n    .brand-name {\n      font-size: 18px;\n      font-weight: 650;\n      letter-spacing: -.035em;\n    }\n    .security {\n      display: inline-flex;\n      align-items: center;\n      justify-content: center;\n      gap: 7px;\n      width: fit-content;\n      margin: 0 auto 20px;\n      padding: 7px 11px;\n      border: 1px solid var(--border);\n      border-radius: 999px;\n      color: var(--muted);\n      font-size: 12px;\n      font-weight: 500;\n      letter-spacing: .01em;\n    }\n    .security svg { width: 14px; height: 14px; color: var(--primary); }\n    .panel {\n      width: 100%;\n      padding: 30px 26px 26px;\n      border: 1px solid var(--border);\n      border-radius: 24px;\n      background: var(--surface);\n      box-shadow: 0 18px 55px rgb(0 0 0 / 18%);\n    }\n    .status-icon {\n      display: grid;\n      width: 48px;\n      height: 48px;\n      place-items: center;\n      margin: 0 auto 19px;\n      border-radius: 16px;\n      background: color-mix(in srgb, var(--primary) 12%, transparent);\n      color: var(--primary);\n    }\n    .status-icon svg { width: 23px; height: 23px; }\n    h1 {\n      margin: 0;\n      text-align: center;\n      font-size: clamp(23px, 6vw, 27px);\n      line-height: 1.2;\n      font-weight: 650;\n      letter-spacing: -.045em;\n    }\n    .intro {\n      max-width: 310px;\n      margin: 11px auto 0;\n      color: var(--muted);\n      text-align: center;\n      font-size: 14px;\n      line-height: 1.65;\n    }\n    .form { display: grid; gap: 17px; margin-top: 28px; }\n    .field { display: grid; gap: 8px; }\n    label { font-size: 13px; font-weight: 550; }\n    .input-wrap { position: relative; }\n    input {\n      width: 100%;\n      height: 48px;\n      padding: 0 48px 0 14px;\n      border: 1px solid var(--border);\n      border-radius: 12px;\n      background: #0F0F15;\n      color: var(--foreground);\n      font-size: 15px;\n      transition: border-color 150ms ease, box-shadow 150ms ease;\n    }\n    input::placeholder { color: #777684; }\n    input:focus-visible { border-color: var(--primary); box-shadow: 0 0 0 3px rgb(196 181 253 / 13%); }\n    input:disabled { opacity: .55; cursor: not-allowed; }\n    .show-password {\n      position: absolute;\n      top: 0;\n      right: 8px;\n      display: grid;\n      width: 34px;\n      height: 48px;\n      place-items: center;\n      padding: 0;\n      border: 0;\n      background: transparent;\n      color: var(--muted);\n      cursor: pointer;\n    }\n    .show-password svg { width: 18px; height: 18px; }\n    .hint { margin: -8px 0 0; color: var(--muted); font-size: 12px; line-height: 1.5; }\n    .button {\n      display: inline-flex;\n      width: 100%;\n      min-height: 48px;\n      align-items: center;\n      justify-content: center;\n      gap: 9px;\n      padding: 11px 18px;\n      border: 1px solid transparent;\n      border-radius: 999px;\n      background: var(--primary);\n      color: var(--primary-foreground);\n      font-size: 14px;\n      font-weight: 650;\n      text-align: center;\n      text-decoration: none;\n      cursor: pointer;\n      transition: filter 150ms ease, transform 150ms ease, opacity 150ms ease;\n    }\n    .button:hover:not(:disabled) { filter: brightness(1.06); }\n    .button:active:not(:disabled) { transform: scale(.985); }\n    .button:disabled { opacity: .48; cursor: not-allowed; }\n    .text-link {\n      display: block;\n      width: fit-content;\n      margin: 20px auto 0;\n      color: var(--primary);\n      font-size: 13px;\n      font-weight: 550;\n      text-align: center;\n      text-decoration: none;\n    }\n    .text-link:hover { text-decoration: underline; text-underline-offset: 4px; }\n    .notice {\n      margin: 22px 0 0;\n      padding: 13px 14px;\n      border: 1px solid var(--border);\n      border-radius: 12px;\n      color: var(--muted);\n      font-size: 13px;\n      line-height: 1.55;\n      text-align: center;\n    }\n    .notice.error { border-color: color-mix(in srgb, var(--danger) 45%, var(--border)); color: var(--danger); }\n    .notice[hidden], [hidden] { display: none !important; }\n    .success-mark {\n      display: grid;\n      width: 54px;\n      height: 54px;\n      place-items: center;\n      margin: 0 auto 20px;\n      border: 1px solid rgb(196 181 253 / 32%);\n      border-radius: 50%;\n      background: rgb(196 181 253 / 11%);\n      color: var(--primary);\n    }\n    .success-mark svg { width: 25px; height: 25px; }\n    .success-copy {\n      margin: 12px auto 0;\n      max-width: 310px;\n      color: var(--muted);\n      text-align: center;\n      font-size: 14px;\n      line-height: 1.65;\n    }\n    .safe-close {\n      display: flex;\n      align-items: center;\n      justify-content: center;\n      gap: 7px;\n      margin: 20px 0 0;\n      color: var(--muted);\n      font-size: 12px;\n      text-align: center;\n    }\n    .safe-close svg { width: 14px; height: 14px; color: var(--primary); }\n    .footer {\n      margin-top: auto;\n      padding-top: 28px;\n      color: #777684;\n      font-size: 11px;\n      line-height: 1.6;\n      text-align: center;\n    }\n    .footer strong { color: var(--muted); font-weight: 550; }\n    @media (max-width: 380px) {\n      .shell { width: min(100% - 28px, 420px); }\n      .panel { padding: 25px 19px 22px; }\n      .topbar { margin-bottom: 44px; }\n    }\n    @media (prefers-reduced-motion: reduce) {\n      *, *::before, *::after { scroll-behavior: auto !important; animation-duration: .01ms !important; transition-duration: .01ms !important; }\n    }\n  </style>\n</head>\n<body>\n  <div class=\"shell\">\n    <header class=\"topbar\">\n      <a class=\"back-link\" id=\"back-to-soundprint\" href=\"soundprint://account\" aria-label=\"Back to SoundPrint\">\n        <svg viewBox=\"0 0 24 24\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"1.8\" stroke-linecap=\"round\" stroke-linejoin=\"round\" aria-hidden=\"true\"><path d=\"m15 18-6-6 6-6\"/><path d=\"M9 12h12\"/></svg>\n        <span>Back to SoundPrint</span>\n      </a>\n    </header>\n\n    <main>\n      <div class=\"brand\" aria-label=\"SoundPrint\">\n        <img class=\"brand-logo\" src=\"data:image/png;base64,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\" width=\"44\" height=\"44\" alt=\"SoundPrint app icon\">\n        <span class=\"brand-name\">SoundPrint</span>\n      </div>\n      <div class=\"security\">\n        <svg viewBox=\"0 0 24 24\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"1.8\" stroke-linecap=\"round\" stroke-linejoin=\"round\" aria-hidden=\"true\"><path d=\"M12 22s8-4 8-11V5l-8-3-8 3v6c0 7 8 11 8 11Z\"/><path d=\"m9 12 2 2 4-4\"/></svg>\n        <span>Official secure password reset</span>\n      </div>\n\n      <section class=\"panel\" id=\"reset-panel\" aria-labelledby=\"page-heading\">\n        <div id=\"reset-content\">\n          <div class=\"status-icon\" aria-hidden=\"true\">\n            <svg viewBox=\"0 0 24 24\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"1.8\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><rect x=\"3\" y=\"10\" width=\"18\" height=\"11\" rx=\"2\"/><path d=\"M7 10V7a5 5 0 0 1 10 0v3\"/><path d=\"M12 14v3\"/></svg>\n          </div>\n          <h1 id=\"page-heading\">Choose a new password</h1>\n          <p class=\"intro\">Set a new password for your SoundPrint account. Choose at least 8 characters.</p>\n\n          <form id=\"password-form\" class=\"form\" hidden>\n            <div class=\"field\">\n              <label for=\"new-password\">New password</label>\n              <div class=\"input-wrap\">\n                <input id=\"new-password\" name=\"new-password\" type=\"password\" autocomplete=\"new-password\" minlength=\"8\" placeholder=\"Enter your new password\" required>\n                <button id=\"show-password\" class=\"show-password\" type=\"button\" aria-label=\"Show password\">\n                  <svg viewBox=\"0 0 24 24\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"1.8\" stroke-linecap=\"round\" stroke-linejoin=\"round\" aria-hidden=\"true\"><path d=\"M2 12s3.6-7 10-7 10 7 10 7-3.6 7-10 7S2 12 2 12Z\"/><circle cx=\"12\" cy=\"12\" r=\"3\"/></svg>\n                </button>\n              </div>\n            </div>\n            <div class=\"field\">\n              <label for=\"confirm-new-password\">Confirm new password</label>\n              <input id=\"confirm-new-password\" name=\"confirm-new-password\" type=\"password\" autocomplete=\"new-password\" minlength=\"8\" placeholder=\"Enter it again\" required>\n            </div>\n            <p class=\"hint\">Use at least 8 characters. Make it unique to your SoundPrint account.</p>\n            <button id=\"submit-button\" class=\"button\" type=\"submit\" disabled>Update password</button>\n          </form>\n\n          <p id=\"waiting\" class=\"notice\" role=\"status\">Verifying your secure password-reset link…</p>\n          <p id=\"error-message\" class=\"notice error\" role=\"alert\" hidden></p>\n          <a id=\"request-link\" class=\"text-link\" href=\"soundprint://account\" hidden>Return to SoundPrint to request a new link</a>\n        </div>\n\n        <div id=\"success-content\" hidden>\n          <div class=\"success-mark\" aria-hidden=\"true\">\n            <svg viewBox=\"0 0 24 24\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"1.9\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><path d=\"m5 12 4 4L19 6\"/></svg>\n          </div>\n          <h1>Your password has been reset</h1>\n          <p class=\"success-copy\">Your SoundPrint password has been updated successfully.</p>\n          <p class=\"safe-close\">\n            <svg viewBox=\"0 0 24 24\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"1.8\" stroke-linecap=\"round\" stroke-linejoin=\"round\" aria-hidden=\"true\"><path d=\"M12 22s8-4 8-11V5l-8-3-8 3v6c0 7 8 11 8 11Z\"/><path d=\"m9 12 2 2 4-4\"/></svg>\n            You can safely close this page.\n          </p>\n          <a class=\"button\" id=\"back-to-sign-in\" href=\"soundprint://account\" style=\"margin-top:26px\">Back to sign in</a>\n        </div>\n      </section>\n    </main>\n\n    <footer class=\"footer\">\n      You are on <strong>soundprint.anchorstuds.com</strong><br>\n      Your password is handled securely by SoundPrint.\n    </footer>\n  </div>\n\n  <script type=\"module\">\n    import { createClient } from \"https://esm.sh/@supabase/supabase-js@2.112.3\";\n\n    const config = __SUPABASE_CONFIG__;\n    const isNewApiKey = config.key.startsWith(\"sb_publishable_\") || config.key.startsWith(\"sb_secret_\");\n    const customFetch = (input, init) => {\n      const headers = new Headers(typeof Request !== \"undefined\" && input instanceof Request ? input.headers : undefined);\n      if (init && init.headers) new Headers(init.headers).forEach((value, key) => headers.set(key, value));\n      if (isNewApiKey && headers.get(\"Authorization\") === \"Bearer \" + config.key) headers.delete(\"Authorization\");\n      headers.set(\"apikey\", config.key);\n      return fetch(input, { ...init, headers });\n    };\n\n    const supabase = createClient(config.url, config.key, {\n      global: { fetch: customFetch },\n      auth: {\n        storage: window.localStorage,\n        persistSession: true,\n        autoRefreshToken: true,\n        flowType: \"pkce\"\n      }\n    });\n\n    const form = document.getElementById(\"password-form\");\n    const waiting = document.getElementById(\"waiting\");\n    const requestLink = document.getElementById(\"request-link\");\n    const errorMessage = document.getElementById(\"error-message\");\n    const passwordInput = document.getElementById(\"new-password\");\n    const confirmInput = document.getElementById(\"confirm-new-password\");\n    const showPasswordButton = document.getElementById(\"show-password\");\n    const submitButton = document.getElementById(\"submit-button\");\n    const resetContent = document.getElementById(\"reset-content\");\n    const successContent = document.getElementById(\"success-content\");\n    let busy = false;\n    let showPassword = false;\n    let recoveryReady = false;\n\n    const eyeIcon = '<svg viewBox=\"0 0 24 24\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"1.8\" stroke-linecap=\"round\" stroke-linejoin=\"round\" aria-hidden=\"true\"><path d=\"M2 12s3.6-7 10-7 10 7 10 7-3.6 7-10 7S2 12 2 12Z\"/><circle cx=\"12\" cy=\"12\" r=\"3\"/></svg>';\n    const eyeOffIcon = '<svg viewBox=\"0 0 24 24\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"1.8\" stroke-linecap=\"round\" stroke-linejoin=\"round\" aria-hidden=\"true\"><path d=\"m3 3 18 18\"/><path d=\"M10.6 10.6a2 2 0 0 0 2.8 2.8\"/><path d=\"M9.9 5.2A11 11 0 0 1 12 5c6.4 0 10 7 10 7a16 16 0 0 1-4.1 4.8\"/><path d=\"M6.2 6.2A17 17 0 0 0 2 12s3.6 7 10 7c1.5 0 2.8-.4 4-1\"/></svg>';\n\n    function updateReadyState(ready) {\n      recoveryReady = ready;\n      waiting.hidden = ready;\n      form.hidden = !ready;\n      requestLink.hidden = ready;\n    }\n\n    function showError(message) {\n      errorMessage.textContent = message;\n      errorMessage.hidden = false;\n    }\n\n    function updateSubmitState() {\n      submitButton.disabled = busy || passwordInput.value.length < 8 || passwordInput.value !== confirmInput.value;\n    }\n\n    function setBusy(value) {\n      busy = value;\n      submitButton.textContent = value ? \"Updating password…\" : \"Update password\";\n      passwordInput.disabled = value;\n      confirmInput.disabled = value;\n      showPasswordButton.disabled = value;\n      updateSubmitState();\n    }\n\n    passwordInput.addEventListener(\"input\", updateSubmitState);\n    confirmInput.addEventListener(\"input\", updateSubmitState);\n\n    showPasswordButton.addEventListener(\"click\", () => {\n      showPassword = !showPassword;\n      passwordInput.type = showPassword ? \"text\" : \"password\";\n      confirmInput.type = showPassword ? \"text\" : \"password\";\n      showPasswordButton.setAttribute(\"aria-label\", showPassword ? \"Hide password\" : \"Show password\");\n      showPasswordButton.innerHTML = showPassword ? eyeOffIcon : eyeIcon;\n    });\n\n    supabase.auth.onAuthStateChange((event, session) => {\n      if (event === \"PASSWORD_RECOVERY\" && session) updateReadyState(true);\n    });\n\n    void supabase.auth.getSession().then(({ data, error }) => {\n      if (error) throw error;\n      const params = new URLSearchParams(window.location.search);\n      if (data.session && (params.has(\"code\") || params.get(\"recovery\") === \"1\")) {\n        updateReadyState(true);\n      } else if (!recoveryReady) {\n        waiting.textContent = \"This reset link is invalid or has expired. Return to SoundPrint to request a new one.\";\n        requestLink.hidden = false;\n      }\n    }).catch((error) => {\n      waiting.textContent = \"We couldn't verify this reset link.\";\n      showError(error instanceof Error ? error.message : \"Request a new password-reset link from SoundPrint.\");\n      requestLink.hidden = false;\n    });\n\n    form.addEventListener(\"submit\", async (event) => {\n      event.preventDefault();\n      errorMessage.hidden = true;\n      if (passwordInput.value.length < 8) {\n        showError(\"Choose a password with at least 8 characters.\");\n        return;\n      }\n      if (passwordInput.value !== confirmInput.value) {\n        showError(\"Your passwords don't match. Check both fields and try again.\");\n        return;\n      }\n\n      setBusy(true);\n      try {\n        const { error } = await supabase.auth.updateUser({ password: passwordInput.value });\n        if (error) throw error;\n\n        form.hidden = true;\n        resetContent.hidden = true;\n        successContent.hidden = false;\n        document.title = \"Password reset · SoundPrint\";\n        await supabase.auth.signOut({ scope: \"local\" }).catch(() => {});\n      } catch (error) {\n        showError(error instanceof Error\n          ? error.message\n          : \"We couldn't update your password. Request a new reset link and try again.\");\n      } finally {\n        if (successContent.hidden) setBusy(false);\n      }\n    });\n  </script>\n</body>\n</html>";

const legalDocuments = {
  privacy: {
    title: "Privacy Policy",
    description: "You can listen offline without an account. Learn what leaves your device, what is on by default and how to delete your data.",
    sections: [
      ["Who is responsible", "Alpha Francis Tichiwangani, an independent developer in Zimbabwe, publishes SoundPrint and decides how the app and its account services use personal information. In this policy, “we” means the publisher. For privacy questions and requests, email soundprint.support@gmail.com."],
      ["What stays on your device", "You can play local music without signing in. SoundPrint reads files and folders you select or allow through Android, including file names, locations, song tags, artwork, lyrics and duration. It uses this information to build your library, play tracks, edit tags and find duplicates. A watched folder can be scanned again in the background. Without access, SoundPrint cannot import or update those files. You can change permissions in Android settings and remove watched folders in SoundPrint."],
      ["Music analysis and playback", "CLAP mood analysis and TwinSense matching run on your device. SoundPrint stores analysis results, numerical representations of audio and your corrections locally. It does not upload your recordings for these features or for playback. Mood labels describe music and listening patterns. They are not a medical assessment. Google Play delivers the model with the Play installation."],
      ["What other people can see", "Android playback controls, connected devices, notifications and the lock screen may show track details and artwork. You can adjust notification visibility in Android. SoundPrint stores playlists, favourites and player settings locally. Editing a file can change the original or create a copy. If you share a track or export a backup, the recipient or storage service you select receives a separate copy. Android backup and device transfer may include selected app preferences."],
      ["Signing in", "An account is optional for local listening. It is needed for account recovery, cloud sync and account-linked Pro access. Supabase handles email, authentication credentials, verification codes, account and session identifiers, and sign-in status. If you choose Google sign-in, Google supplies an identity token and may supply your email, name and profile picture. SoundPrint uses profile information to display your username and initial. We use your email for verification, security, recovery and deletion requests. Never send passwords or verification codes to support."],
      ["Listening history and cloud sync", "Listening history, cloud sync and routine learning are optional and off by default in updated versions. Earlier versions enabled them by default. Saved choices are preserved. Review them in Settings under Listening & personalization. History records plays, skips, listening times and playback progress. Signed-out history stays on the device. When signed in with history and sync enabled, SoundPrint sends account, event and track identifiers, event type, time, position and duration to Supabase. Sync may run in the background and resume after reconnecting. It lets you restore listening statistics across devices without sending the music itself."],
      ["How recommendations work", "Personal Intelligence uses listening patterns to suggest music, playlists and times to listen. With routine learning, history and cloud sync enabled, signed-in users also sync mood labels, days, hours, start times and session counts. Routine records exclude titles, artists and track identifiers. SoundPrint matches routines to music on your device. You can change Listening history, Learn my listening routines, sync and recommendation settings. To erase saved records, use Manage your data."],
      ["Lyrics and karaoke", "Online searches and requests for word timing can send a search phrase, title, artist, album, track length or provider track ID to LRCLIB, lyrics.ovh or Better Lyrics. If a title is missing, it may come from a file name. Providers receive connection details, including your IP address. Audio is not sent for lyrics. To avoid these requests, use embedded or local lyrics and skip online search and online timing features."],
      ["What lyrics services keep", "LRCLIB says it stores search terms with hit counts separately from account identity and IP address. Its operational logs may include the requested URL. Better Lyrics says it keeps API request logs for up to seven days, then keeps anonymous aggregate statistics. We cannot give a retention period for lyrics.ovh. These independent providers control their logs. Deleting a SoundPrint account does not erase their records."],
      ["Importing music from a link", "If you import an HTTPS link, your device contacts the selected host and any permitted redirect destinations. They receive the requested URL and standard connection details. A URL may contain a private access token. Only use links you trust. You can import local files instead."],
      ["Optional diagnostics", "Share anonymous diagnostics is off by default. When enabled, SoundPrint sends the operation name, duration, type and success or error status to our Cloudflare service to find slow or failing features. This covers operations such as startup, playback, scanning, imports and lyrics searches. The stored measurements include the platform and exclude account and device identifiers, song details, paths and exception text. Cloudflare Workers Analytics Engine retains measurements for three months. Turning the setting off stops future collection."],
      ["Founder Access and Pro", "Supabase stores account-linked access rights and Founder claims so SoundPrint can check and restore Pro features. Founder Access is free. Deleting the account removes the linked entitlement and releases the Founder place."],
      ["Google Play Billing", "Google Play Billing handles checkout for paid Pro access. You give payment details to Google Play. SoundPrint does not receive your full card number or security code. Google Play provides purchase information that can include the product ID, purchase token, order ID, purchase time and status, and any renewal, expiry or refund details. We use these details to verify purchases with Google, grant or restore Pro, prevent fraud and resolve billing questions. We may link a purchase to your SoundPrint account to manage access. Google processes payments under its privacy policy at https://policies.google.com/privacy."],
      ["Purchase records and cancellation", "We keep purchase records for as long as needed to provide access, resolve disputes and meet tax or accounting obligations. After account deletion, we retain only records still needed for those purposes. Google keeps its own transaction records. To stop renewal, open Google Play, select your profile, then Payments and subscriptions, Subscriptions, SoundPrint and Cancel subscription. Uninstalling the app or deleting your SoundPrint account does not cancel renewal."],
      ["Website and support", "Cloudflare serves our policy, recovery and deletion pages. The policy page does not require sign-in. Account pages send the information you enter to Supabase for verification and may use browser storage for authentication. Password recovery may load Google Fonts and software from esm.sh. These hosts receive connection details. If you email support, we receive your address, message and attachments through Gmail. We use them to answer you and retain them while needed to resolve the matter or meet a legal duty."],
      ["Why we use information", "We use information needed to provide requested features, perform account obligations and meet legal duties. Where permitted, we rely on legitimate interests in securing accounts, preventing abuse and keeping services reliable, subject to your rights. We rely on consent for optional diagnostics and where the law requires it. You can withdraw consent without charge. We do not sell personal information or use it for targeted advertising. We may disclose information when required by law or necessary to establish or defend legal claims."],
      ["Processing outside Zimbabwe", "Our primary Supabase database is in London, United Kingdom. Google, Cloudflare, lyrics providers and hosts you choose may process requests in other countries. Online requests reveal technical details such as IP address, time and client information. Zimbabwe’s Cyber and Data Protection Act requires adequate protection or another permitted basis for international transfers. Where written consent is required, it must be obtained separately. Reading this policy does not give consent. Contact us for information about recipients and safeguards."],
      ["Security and retention", "SoundPrint uses encrypted HTTPS connections, authenticated account requests and verification checks for destructive actions. Security systems can record sign-in activity and use a protected representation of an email address to limit repeated reset requests. We retain account information while the account is open and synced records until erased or the account is deleted. Reset timestamps prevent older copies from being uploaded again. They remain linked to the account until deletion. Security logs and residual backups may persist until the provider’s security or backup cycle ends, or longer if legally required."],
      ["Delete selected information", "Open Settings or Account and choose Manage your data. You can also visit https://soundprint.anchorstuds.com/data-deletion to clear account history or routines, or reset your profile. Follow the email verification and confirmation steps. The app also offers local controls for signed-out history, mood analysis, corrections, playlists and favourites. Clear device-only records on each device. New listening can create new records if collection remains enabled."],
      ["Delete your account", "Choose Delete account in Account or visit https://soundprint.anchorstuds.com/account-deletion. Verify your email and confirm permanent deletion. This removes your account and linked active cloud records, subject to the purchase record exceptions above. Signing out or uninstalling alone leaves the account open. Deleting the account does not erase local music, local library records or exported backups. Clear app storage to remove private app data and delete exported copies separately."],
      ["Age and parental consent", "SoundPrint and its optional accounts are for people aged 13 and older. If you are under 13, do not use SoundPrint or create an account. In Zimbabwe, users aged 13 to 17 need consent from a parent or legal guardian before we process their personal information. We must take reasonable steps to verify that permission. Where the law requires written consent, agreeing to this policy alone is insufficient. A parent or guardian can email soundprint.support@gmail.com to ask about consent, request access or deletion, or report an account created without permission. Please do not send identity documents by ordinary email."],
      ["Your rights", "You can ask what information we hold, how we obtained it, how we use it and who receives it. You can request access, object to processing, correct misleading or inaccurate information, request deletion and withdraw consent. You may object to direct marketing free of charge. We may need to verify your identity or authority before acting. Email soundprint.support@gmail.com. You may also complain to the Postal and Telecommunications Regulatory Authority of Zimbabwe (POTRAZ), Zimbabwe’s Data Protection Authority, at https://www.potraz.gov.zw/."],
      ["Changes to this policy", "We may change this policy as our features or legal obligations change. We publish updates at https://soundprint.anchorstuds.com/privacy and in SoundPrint under About & Legal. We will identify the effective date, explain material changes and request fresh consent where required."]
    ]
  },
  terms: {
    title: "Terms of Service",
    description: "How to use SoundPrint, look after your music and manage your account, Pro access and purchases.",
    sections: [
      ["Who provides SoundPrint", "Alpha Francis Tichiwangani, an independent developer based in Zimbabwe, provides SoundPrint. These terms cover the Android app, related account services and SoundPrint support pages. In these terms, “we” means the publisher and “you” means the person using SoundPrint. Contact us at soundprint.support@gmail.com."],
      ["Your agreement", "Please read these terms before using SoundPrint. By choosing to use the service, you agree to these terms to the extent allowed by law. If you disagree, you can stop using it. You can still request your data, close an account or exercise your legal rights. Agreement to these terms does not replace any separate consent required to process personal information."],
      ["Age and eligibility", "You must be aged 13 or older to use SoundPrint or create an account. If you cannot enter this agreement on your own, ask a parent or legal guardian to review and accept it with you. In Zimbabwe, users aged 13 to 17 need a parent’s or legal guardian’s consent before we process personal information. Wait for any required verification before signing up or using online features. Get any required permission for purchases separately."],
      ["Local playback", "SoundPrint plays and organises audio you provide. You can listen locally without creating an account. SoundPrint does not supply a streaming catalogue or grant rights to songs, lyrics or artwork. You keep the rights you already have in your files and edits."],
      ["Imports and sharing", "Use files and direct HTTPS links you are authorised to access. Only download, convert, copy, edit or share material when you have permission or the law allows it. A working link alone does not give that permission. Do not bypass copy protection or use SoundPrint to distribute infringing material. If you share a file or backup, the destination receives a copy that you control separately."],
      ["Edits, deletion and backups", "Check the selected tracks and destination before you confirm. Tag edits can change original files. Conversions can affect quality. Restoring a backup can replace more recent changes. Removing a library entry and deleting a file from storage have different effects. Keep a separate copy of anything you cannot replace. Listening history sync cannot restore missing audio."],
      ["Recommendations and matching", "CLAP analyses music on your device. TwinSense helps identify similar or duplicate tracks. Personal Intelligence uses listening patterns for suggestions. Mood labels, matches and recommendations can be wrong. Review the results before changing your library, particularly before deleting a possible duplicate."],
      ["Lyrics and karaoke", "Online searches and timing requests may contact LRCLIB, lyrics.ovh or Better Lyrics. Results can be incomplete, inaccurate or unavailable. Check the match before saving lyrics or applying suggested metadata. Rights in lyrics and artwork belong to their respective owners. A search result does not give you a licence to republish it."],
      ["Connectivity and providers", "Some features depend on your Android version, hardware, permissions, installed components and third-party services. Downloads and sync may use mobile data and incur charges from your provider. Google Play terms apply to your use of the store. Services you access independently may have their own terms. Our obligations to you remain subject to applicable law."],
      ["Account security", "Use an email address you control. Protect your device, passwords, sign-in links and verification codes. Never send a password or code to support. If you suspect someone has used your account, secure the email account, reset your credentials and contact us promptly."],
      ["Listening and sync", "Listening history, cloud sync and routine learning are optional and off by default in updated versions. Earlier versions enabled them by default. Saved choices are preserved. Review them in Settings under Listening & personalization. Signed-in devices may sync listening events and learned routines in the background. You can change these settings or use Manage your data to erase selected records. Turning a setting off may leave previously stored records in place. The Privacy Policy explains the controls, providers and international processing at https://soundprint.anchorstuds.com/privacy."],
      ["Closing your account", "Use Delete account in Account or visit https://soundprint.anchorstuds.com/account-deletion. Verify your email and confirm deletion. This permanently removes the account, its linked cloud records and Founder Access, except for purchase records retained as described in the Privacy Policy. Cancel any subscription separately in Google Play. Signing out or uninstalling does not delete an account. Local files and exported backups must be managed separately. For selected data only, visit https://soundprint.anchorstuds.com/data-deletion."],
      ["Paid Pro access", "SoundPrint uses Google Play Billing for paid Pro access. Viewing a price or tapping a locked feature does not authorise a charge. Founder Access remains free."],
      ["How Founder Access works", "Founder Access is a limited, free offer. Sign in with a verified email and claim a place while the offer is available. A displayed place count can change before your request completes. Access begins when the account service confirms the claim. A failed or pending request does not reserve a place."],
      ["Keeping your access", "A confirmed Founder claim gives that account lifetime Pro access without recurring fees. Use the same account on another device. An internet connection may be needed to check access. Founder Access does not renew or incur charges. Deleting the account releases its place, which someone else can claim. Opening another account does not restore the claim."],
      ["Before you confirm", "Check the features, price, currency, taxes, duration and any trial or renewal terms shown at checkout. You can leave before confirming. Google Play handles payment. Pro access depends on a verified purchase. Keep your receipt and use the same Google Play account when restoring a purchase."],
      ["Payments and renewal", "Google Play handles payment. SoundPrint may verify a purchase with Google to grant or restore access. A one-time purchase does not renew. A subscription marked as auto-renewing continues at the disclosed interval until cancelled. If a trial converts to paid access, the offer will state when charges start and how much you will pay. Cancel before renewal or the trial deadline to avoid the next charge."],
      ["Cancellation and refunds", "For a Google Play subscription, open Google Play, tap your profile, choose Payments and subscriptions, then Subscriptions, select SoundPrint and choose Cancel subscription. Cancel separately before deleting your SoundPrint account. Uninstalling does not cancel a subscription. Ordinarily you keep access through the paid period and cancellation alone does not refund it. Use Google Play’s refund process or contact us with the order reference. Store rules cannot remove mandatory legal remedies."],
      ["Zimbabwean consumer rights", "Where section 53 of Zimbabwe’s Consumer Protection Act applies, you may cancel an electronic transaction without giving a reason or paying a penalty within seven days after receiving the goods or concluding the agreement, as applicable. A payment covered by that right must be refunded in full within fourteen days of cancellation. Email us to exercise this right. Other statutory rights remain available."],
      ["Permission to use the app", "We grant you a limited, non-exclusive licence to install and use SoundPrint on compatible devices you control, subject to these terms and applicable store rules. We and our licensors retain rights in the software and branding. Third-party and open-source components remain subject to their own licences. Nothing here restricts rights those licences or applicable law give you."],
      ["Protecting the service", "Do not impersonate others, access another person’s account without permission, interfere with the service, evade access checks or manipulate Founder claims or purchases. Do not resell account access or distribute modified copies as official SoundPrint releases. Report suspected abuse or a security issue privately to support."],
      ["Interruptions and restrictions", "Maintenance, outages or provider changes may interrupt online features. We may restrict affected access where reasonably necessary to prevent abuse, protect accounts or comply with law. Where lawful and practical, we will explain the reason and give you a way to challenge the decision. Contact support if an access check fails or you believe a restriction is mistaken."],
      ["Quality and responsibility", "We are responsible for providing SoundPrint with the care and quality required by law. No software works on every device or can guarantee every match, edit or recovery. If something goes wrong, contact us so we can investigate. Nothing here excludes liability that law does not allow us to exclude or limits a mandatory right to repair, replacement, refund, compensation or another remedy."],
      ["Questions and complaints", "Email soundprint.support@gmail.com with the feature, app version, what happened and the outcome you seek. For a rights complaint, identify the material, your rights and how we can reach you. Do not include private library backups, payment credentials or verification codes. You may also approach the Consumer Protection Commission in Zimbabwe, another competent regulator or a court with jurisdiction."],
      ["Applicable law", "Zimbabwean law governs these terms, subject to mandatory protections in your place of residence. You may use any forum available to you by law. If a provision cannot be enforced, the remaining provisions continue to apply to the extent permitted by law."],
      ["Changes to these terms", "We may update these terms as SoundPrint or the law changes. We will publish the effective date at https://soundprint.anchorstuds.com/terms and in About & Legal. We will give reasonable advance notice of material changes where practical and seek agreement when required. Changes do not retrospectively remove accrued rights or convert free access into a paid commitment. You can save or print this page for your records."]
    ]
  },
  "pro-terms": {
    title: "Pro and Founder Access Terms",
    description: "How paid Pro purchases and free Founder Access work.",
    sections: [
      ["Getting Pro", "Google Play Billing handles paid Pro purchases. The offer shows the included features, price and duration. Use the Google Play account that made the purchase to restore eligible access. Founder Access is a separate free offer."],
      ["Founder Access", "Founder Access is a free, limited offer for eligible accounts while spots remain. The app displays current eligibility and availability. A verified account email is required to claim it. If a claim succeeds, that account receives the lifetime Pro entitlement described in the app. Deleting the account releases its Founder spot back into the available pool."],
      ["Account and feature access", "Founder Access is linked to the account that claimed it. Keep access to that account to use the entitlement. Pro features may depend on compatible devices, Android permissions, or third-party services."],
      ["Renewal and cancellation", "One-time purchases do not renew. Auto-renewing plans continue at the interval shown at checkout until cancelled. Cancel in Google Play under Payments and subscriptions, then Subscriptions. Cancel before a trial ends to avoid the first charge. See Refunds and Cancellation for refund options."]
    ]
  },
  refunds: {
    title: "Refunds and Cancellation",
    description: "How to stop renewal or request a refund through Google Play.",
    sections: [
      ["Cancel a subscription", "For a subscription purchased through Google Play Billing, open Google Play with the purchasing account. Tap your profile, then Payments and subscriptions, Subscriptions, SoundPrint and Cancel subscription. Follow the prompts. Cancel before the next billing date or trial deadline. Uninstalling SoundPrint or deleting your account does not cancel billing. One-time purchases and free Founder Access do not renew."],
      ["Request a refund", "Cancellation normally leaves access in place until the paid period ends and does not automatically refund earlier charges. Request a refund through Google Play at https://support.google.com/googleplay/answer/2479637 or email us. Eligibility depends on the purchase, timing and applicable law. A refund may end the corresponding paid access. Your statutory rights, including the Zimbabwean cancellation rights described in the Terms of Service where applicable, remain intact."],
      ["Contact", "For a question about a SoundPrint purchase, contact soundprint.support@gmail.com and include the store order reference. Do not send payment-card numbers or passwords."]
    ]
  },
  copyright: {
    title: "Copyright and Music Rights",
    description: "Soundprint plays music you select; it does not provide a streaming catalogue.",
    sections: [
      ["Your music", "You are responsible for having the rights or permission needed to access and use audio files you import. Soundprint does not grant rights to music stored on your device and does not upload your audio for playback or on-device analysis."],
      ["Metadata and lyrics", "Song metadata is saved to a local file or copy only when you choose to edit tags. Lyrics lookup results come from independent third-party services; those services and rightsholders control rights in lyrics and other third-party material."],
      ["Contact", "If you believe Soundprint itself infringes a right, email soundprint.support@gmail.com with the material, the right you own or represent, and how to contact you. For material returned by an independent lyrics provider, contact that provider as well."]
    ]
  },
  deletion: {
    title: "Account and Data Deletion",
    description: "Delete an account from the app or from this web page; local music stays on your device.",
    sections: [
      ["In-app deletion", "Open Account in Soundprint, choose Delete account, verify the account email with the six-digit code, and type SOUNDPRINT/DELETE. Successful deletion permanently removes the signed-in account and linked cloud records. Your local audio files and local library are not deleted. Cancel any subscription separately in Google Play before deleting your account. Google keeps its own purchase records."],
      ["External deletion", "You can request account deletion using the form on this page without reinstalling Soundprint. The form verifies the account email and requires you to type SOUNDPRINT/DELETE before deletion."],
      ["Data kept on this device", "Deleting your account does not clear local music, library entries, or local listening history. You can clear local library data and history separately in Settings. Provider backup and security-log retention periods must be confirmed before this draft is finalized."]
    ]
  }
};

function deletionPage(config, dataOnly) {
  const logo = htmlTemplate.match(/data:image\/png;base64,[a-zA-Z0-9+/=]+/)?.[0];
  const title = dataOnly ? "Delete selected data" : "Delete your account";
  const phrase = dataOnly ? "DELETE DATA" : "SOUNDPRINT/DELETE";
  const choices = [
    ["history", "Listening history", "Synced plays, skips and listening time"],
    ["routines", "Learned routines", "Saved listening patterns and suggestions"],
    ["profile", "SoundPrint profile", "Reset username, display name and photo"]
  ];
  return `<!doctype html>
<html lang="en"><head>
<meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<meta name="referrer" content="no-referrer"><title>${title} · SoundPrint</title>
<style>
:root{color-scheme:dark;font:16px/1.5 system-ui,sans-serif;background:#09090f;color:#f9f8ff;--accent:#cdb7ff;--line:#3b3846;--muted:#bdbacb}
*{box-sizing:border-box}
body{margin:0;min-height:100vh;padding:clamp(22px,6vh,64px) 16px;background:radial-gradient(ellipse 380px 320px at 50% 0,#292339,transparent)}
main{margin:auto;max-width:490px}
header,footer,.progress{display:flex;align-items:center;justify-content:center;gap:12px}
header{font-size:22px;letter-spacing:-.8px;font-weight:750;margin:0 0 24px}
header img{border-radius:11px}
section{padding:clamp(20px,5vw,30px);border:1px solid var(--line);border-radius:26px;background:#15141e}
.progress{justify-content:space-between;font-size:12px;letter-spacing:1.6px;font-weight:700;color:var(--accent)}
progress{accent-color:var(--accent);height:8px;width:100px}
h1{font-size:clamp(24px,6vw,30px);line-height:1.2;letter-spacing:-1px;margin:15px 0 12px}
p,small{color:var(--muted);overflow-wrap:anywhere}
p{margin:10px 0 18px}
strong,b{color:#f9f8ff}small{display:block;font-weight:400;font-size:14px}
fieldset,.effects{border:0;padding:0;margin:18px 0;border-block:1px solid var(--line)}
.effects p{font-size:14px;margin:14px 0}
label,legend{display:block;font-size:15px;font-weight:650;margin:14px 0 8px}
label.pick{display:flex;align-items:center;gap:13px;margin:0;padding:13px 0;cursor:pointer}
.pick+.pick{border-top:1px solid #2c2a37}
input,button{font:inherit;border-radius:13px}
input:not([type=checkbox]),button{width:100%;padding:14px}
input:not([type=checkbox]){background:#0c0b12;color:inherit;border:1px solid #514d61}
input[type=checkbox]{accent-color:var(--accent);width:21px;height:21px;flex:none;margin:0}
button{cursor:pointer;border:1px solid transparent;background:var(--accent);font-weight:700;color:#221931;margin-top:14px}
button:disabled{cursor:default;opacity:.55}
button.secondary{background:transparent;border-color:var(--line);color:var(--accent);font-size:15px}
.danger{background:#ffb4b0;color:#411316}
:focus-visible{outline:3px solid var(--accent);outline-offset:3px}
[hidden],#feedback:empty{display:none}
#feedback{color:#ffc5c2;font-size:14px;margin:14px 0 0}
#summary{padding-left:20px}
a{color:var(--accent);text-underline-offset:3px}
aside,footer{margin:20px 0 0;font-size:14px;text-align:center;color:var(--muted)}
aside a{display:block;font-weight:650;margin-top:4px}
footer{gap:20px;flex-wrap:wrap}
</style></head><body><main>
<header>${logo ? `<img alt="" width="38" height="38" src="${logo}">` : ""}SoundPrint</header>
<section>
<div class="progress"><span id="step">STEP 1 OF 3</span><progress id="bar" max="3" value="1" aria-label="Progress"></progress></div>
<h1 id="heading" tabindex="-1">${title}</h1>
<form id="flow" method="post">
<div id="start">
${dataOnly ? `<p>Choose what to remove from SoundPrint. Your account and membership stay.</p>
<fieldset aria-label="Cloud data">
<label class="pick"><input type="checkbox" id="all">Select all cloud data below</label>
${choices.map(([key,name,detail]) => `<label class="pick"><input type="checkbox" value="${key}" data-choice="${name}"><span>${name}<small>${detail}</small></span></label>`).join("")}
</fieldset>
<p><small>Synced copies clear when updated devices reconnect. For local data, use Settings → Sensitive in the app.</small></p>` :
`<p>Verify your email, then confirm deletion with a second code.</p>
<div class="effects"><p><strong>Deleted from SoundPrint</strong><br>Your account, profile, synced history and learned routines.</p>
<p><strong>Kept on your device</strong><br>Music files, local library and playlists.</p></div>
<aside>Want to keep your account?<a href="/data-deletion">Delete selected data instead</a></aside>`}
<label for="email">Account email</label><input id="email" type="email" required maxlength="254" autocomplete="email" placeholder="you@example.com">
</div>
<div id="codes" hidden>
<p id="explain"></p>
<div id="entry" hidden><label for="code" id="codeLabel">Verification code</label>
<input id="code" inputmode="numeric" pattern="[0-9]{6}" maxlength="6" autocomplete="one-time-code" placeholder="6 digits"></div>
</div>
<div id="review" hidden>
<p id="owner"></p>
<ul id="summary"></ul>
<p>${dataOnly ? "Your account, membership and music files stay. Future listening can create new data." : "Your account and linked cloud data will be deleted. Cancel subscriptions separately in Google Play. Some purchase records may be retained as explained in the Privacy Policy."}</p>
<p><strong>This cannot be undone.</strong></p>
<label for="phrase">Type ${phrase} to confirm</label><input id="phrase" autocomplete="off" spellcheck="false" autocapitalize="characters">
</div>
<p id="feedback" role="alert"></p>
<button type="submit" id="next">Send verification code</button>
<button type="button" class="secondary" id="resend" hidden>Resend code</button>
<button type="button" class="secondary" id="cancel" hidden>Cancel and start over</button>
</form>
<div id="done" hidden><p>${dataOnly ? "Your SoundPrint account is still active." : "Your music files and local library are unchanged."}</p></div>
</section>
${dataOnly ? `<aside>Leaving SoundPrint?<a href="/account-deletion">Review account deletion</a></aside>` : ""}
<footer><a href="/privacy">Privacy policy</a><a href="mailto:soundprint.support@gmail.com">Contact support</a></footer>
</main>
<script>
(() => {
  const cfg = ${config};
  const requiredPhrase = "${phrase}";
  const dataOnly = ${dataOnly};
  const $ = id => document.getElementById(id);
  const picks = [...document.querySelectorAll("[data-choice]")];
  let stage = "start", email = "", owner = "", session = "", ticket = "", expires = 0;
  let categories = [], labels = [], busy = false, cooldown = 0;
  function draw(moveFocus = false) {
    const code = stage === "first" || stage === "second";
    const wait = Math.max(0, Math.ceil((cooldown - Date.now()) / 1000));
    const step = stage === "start" || stage === "first" ? 1 : stage === "review" || stage === "done" ? 3 : 2;
    $("step").textContent = stage === "done" ? "COMPLETE" : "STEP " + step + " OF 3";
    $("bar").value = step;
    $("start").hidden = stage !== "start";
    $("email").disabled = stage !== "start" || busy;
    for (const pick of picks) pick.disabled = stage !== "start" || busy;
    if (dataOnly) {
      const count = picks.filter(p => p.checked).length;
      $("all").disabled = stage !== "start" || busy;
      $("all").checked = count === picks.length;
      $("all").indeterminate = count > 0 && count < picks.length;
    }
    $("flow").hidden = stage === "done";
    $("done").hidden = stage !== "done";
    $("codes").hidden = !code && stage !== "send";
    $("entry").hidden = !code;
    $("code").disabled = !code || busy;
    $("code").required = code;
    $("review").hidden = stage !== "review";
    $("phrase").disabled = stage !== "review" || busy;
    $("resend").hidden = !code;
    $("resend").disabled = busy || wait > 0;
    $("resend").textContent = wait ? "Resend in " + wait + "s" : "Resend code";
    $("cancel").hidden = stage === "start";
    $("cancel").disabled = busy;
    $("next").disabled = busy || (stage === "send" && wait > 0) ||
      (stage === "start" && dataOnly && !picks.some(p => p.checked)) ||
      (stage === "review" && $("phrase").value !== requiredPhrase);
    $("next").className = stage === "review" ? "danger" : "";
    $("next").textContent = busy ? "Please wait…" : ({
      start: "Send verification code", first: "Verify email",
      send: wait ? "Send second code in " + wait + "s" : "Send second code",
      second: "Review deletion", review: dataOnly ? "Delete selected data" : "Permanently delete account"
    })[stage] || "Done";
    if (moveFocus) {
      if (stage !== "start") $("heading").textContent = ({
        first: "Check your email", send: "Request a second code", second: "Enter the second code",
        review: "Review permanent deletion", done: dataOnly ? "Selected data deleted" : "Account deleted"
      })[stage];
      $("explain").textContent = stage === "first" ? "Check " + email + " for a code if registered."
        : stage === "send" ? "Your email is verified. Request a fresh code to continue."
        : "Use the latest code sent to " + email + ".";
      $("codeLabel").textContent = stage === "first" ? "Verification code" : "Second code";
      $("heading").focus();
    }
  }
  async function post(path, payload, auth = false) {
    if (auth && !session) throw Error("Session expired. Start again.");
    const headers = { apikey: cfg.key, "Content-Type": "application/json" };
    if (auth) headers.Authorization = "Bearer " + session;
    let response;
    try {
      response = await fetch(cfg.url + path, {
        method: "POST", headers, body: JSON.stringify(payload), redirect: "error",
        credentials: "omit", cache: "no-store", signal: AbortSignal.timeout(25000)
      });
    } catch {
      throw Error("Couldn’t confirm the request. Check your connection.");
    }
    // Keep the visible response identical for known and unknown addresses.
    if (path.startsWith("/auth/v1/otp") && response.status < 500) return;
    if (!response.ok) {
      if (response.status === 429) throw Error("Please wait and try again.");
      if (response.status === 400 || response.status === 401 || response.status === 403) {
        throw Error("Code or session expired. Request a new code.");
      }
      throw Error("Service unavailable. Try again later.");
    }
    if (response.status !== 204) return response.json();
  }
  function signOut() {
    if (session) {
      void fetch(cfg.url + "/auth/v1/logout?scope=local", {
        method: "POST", redirect: "error", credentials: "omit", keepalive: true,
        headers: { apikey: cfg.key, Authorization: "Bearer " + session }
      }).catch(() => {});
    }
    session = ticket = "";
  }
  async function send(second) {
    if (Date.now() < cooldown) return;
    const redirect = "?redirect_to=" + encodeURIComponent(
      "https://soundprint.anchorstuds.com/${dataOnly ? "data-deletion" : "account-deletion"}" +
      (second ? "?step=confirm" : ""));
    await post("/auth/v1/otp" + redirect, { email, create_user: false });
    cooldown = Date.now() + 60000;
    $("code").value = "";
    stage = second ? "second" : "first";
  }
  async function advance(resending) {
    if (busy || stage === "done") return;
    busy = true;
    $("feedback").textContent = "";
    draw();
    try {
      if (stage === "start") {
        const selected = picks.filter(p => p.checked);
        categories = selected.map(p => p.value).sort();
        labels = selected.map(p => p.dataset.choice);
        if (dataOnly && !categories.length) throw Error("Choose data to delete.");
        email = $("email").value.trim().toLowerCase();
        await send(false);
      } else if (stage === "send" || resending) {
        await send(stage !== "first");
      } else if (stage === "first" || stage === "second") {
        const token = $("code").value.trim();
        if (!/^[0-9]{6}$/.test(token)) throw Error("Enter six digits.");
        $("code").value = "";
        if (stage === "first") {
          const login = await post("/auth/v1/verify", { email, token, type: "email" });
          if (!login?.user?.id || login.user.email?.toLowerCase() !== email || !login.access_token) {
            throw Error("Invalid or expired code.");
          }
          owner = login.user.id;
          session = login.access_token;
          stage = "send";
        } else {
          ${dataOnly ? `const proof = await post("/functions/v1/manage-data", { action: "verify", categories, token }, true);
          if (proof?.success !== true || proof?.expires_in_seconds !== 300 || !proof.proof) {
            throw Error("Invalid or expired code.");
          }
          ticket = proof.proof;
          expires = Date.now() + 300000;` : `const proof = await post("/functions/v1/delete-account", { action: "verify", email, token }, true);
          if (proof?.success !== true || proof?.verified !== true || proof?.expires_in_seconds !== 600) {
            throw Error("Invalid or expired code.");
          }
          expires = Date.now() + 600000;`}
          $("owner").textContent = email;
          $("summary").replaceChildren();
          for (const label of labels) {
            const item = document.createElement("li");
            item.textContent = label;
            $("summary").append(item);
          }
          stage = "review";
        }
      } else if (stage === "review") {
        if ($("phrase").value !== requiredPhrase) throw Error("Check the confirmation phrase.");
        $("phrase").value = "";
        stage = "send";
        if (Date.now() >= expires) throw Error("Verification expired. Request a new code.");
        try {
          ${dataOnly ? `const result = await post("/functions/v1/manage-data",
            { action: "erase", categories, proof: ticket, confirmation: requiredPhrase }, true);
          if (result?.success !== true || result.owner !== owner ||
              JSON.stringify(result.categories) !== JSON.stringify(categories)) throw Error();` : `const result = await post("/functions/v1/delete-account",
            { action: "delete", confirmation: requiredPhrase }, true);
          if (result?.success !== true) throw Error();`}
        } catch {
          throw Error("Deletion not confirmed. Check your account before retrying.");
        }
        signOut();
        stage = "done";
      }
    } catch (err) {
      $("feedback").textContent = err instanceof SyntaxError ? "Unexpected response. Try again." : err.message;
    } finally {
      busy = false;
      draw(true);
    }
  }
  if (dataOnly) {
    $("all").onchange = () => {
      for (const pick of picks) pick.checked = $("all").checked;
      draw();
    };
    for (const pick of picks) pick.onchange = () => draw();
  }
  $("phrase").oninput = () => draw();
  $("flow").onsubmit = event => { event.preventDefault(); if (!$("next").disabled) void advance(false); };
  $("resend").onclick = () => { if (!$("resend").disabled) void advance(true); };
  $("cancel").onclick = () => { if (!busy) { signOut(); location.replace(location.pathname); } };
  window.addEventListener("pagehide", signOut);
  window.addEventListener("pageshow", event => { if (event.persisted) location.reload(); });
  setInterval(() => { if (stage === "first" || stage === "send" || stage === "second") draw(); }, 1000);
  draw();
})();
</script></body></html>`;
}

function escapeHtml(value) {
  return String(value).replace(/[&<>"']/g, (character) => ({
    "&": "&amp;", "<": "&lt;", ">": "&gt;", "\"": "&quot;", "'": "&#39;"
  })[character]);
}

const privacyChapters = [
  ["overview", "About SoundPrint", 1],
  ["library", "Your music and device", 3],
  ["sync", "Accounts and listening", 3],
  ["online", "Lyrics and online tools", 4],
  ["billing", "Pro and payments", 3],
  ["protection", "Data use and security", 4],
  ["deletion", "Deleting your data", 2],
  ["rights", "Your rights and choices", 3]
];

const termsChapters = [
  ["agreement", "Using SoundPrint", 3],
  ["library", "Your music and files", 3],
  ["features", "Analysis and online tools", 3],
  ["account", "Accounts and privacy", 3],
  ["access", "Pro and Founder Access", 3],
  ["billing", "Purchases and refunds", 4],
  ["conduct", "Fair use and service access", 3],
  ["rights", "Your rights and support", 4]
];

function legalLayout(title, description, content, meta = "") {
  const logo = htmlTemplate.match(/data:image\/png;base64,[a-zA-Z0-9+/=]+/)?.[0];
  const wave = Array.from({length: 73}, (_, i) => {
    const height = Math.round(5 + (0.55 + 0.45 * Math.sin(i * 2.3) ** 2) *
      (135 * Math.exp(-(((i - 38) / 8) ** 2)) + 75 * Math.exp(-(((i - 19) / 7) ** 2)) +
        88 * Math.exp(-(((i - 55) / 6) ** 2))));
    return `<rect x="${i*6}" y="${75-height/2}" width="3.5" height="${height}" rx="1.5"/>`;
  }).join("");
  return `<!doctype html><html lang="en"><head>
<meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<meta name="referrer" content="no-referrer"><title>${escapeHtml(title)} · SoundPrint</title>
<style>
:root{color-scheme:dark;--ink:#f7f5ff;--text:#c9c6d5;--accent:#c9b4ff;--muted:#ada8be;--line:#302e3b;font:16px/1.65 system-ui,sans-serif;background:#0c0c12;color:var(--ink)}
*{box-sizing:border-box}body{margin:0;background:radial-gradient(ellipse 52% 360px at 75% 0,#241e38,transparent)}
.shell{width:min(1080px,90%);margin:auto}a{color:var(--accent);text-underline-offset:.22em;overflow-wrap:anywhere}
i{display:inline-block;flex:none;width:8px;height:8px;border-top:1.5px solid;border-right:1.5px solid;transform:rotate(45deg);margin:0 4px 1px 2px}a:hover{color:white}a:focus-visible,summary:focus-visible{outline:2px solid var(--accent);outline-offset:4px;border-radius:4px}
header,footer,.brand{display:flex;align-items:center;gap:10px}header,footer{justify-content:space-between;border-bottom:1px solid var(--line);padding:20px 0;font-size:.89rem}
.brand{font-weight:700;font-size:1.12rem;letter-spacing:-.04em}.brand img{border-radius:10px}header a,.toc a,.entry,footer a{text-decoration:none}
.hero{position:relative;isolation:isolate;padding:50px 0 42px;border-bottom:1px solid var(--line)}
svg{position:absolute;right:0;top:50%;width:41%;transform:translateY(-50%);z-index:-1}
h1,h2,h3,p{margin:0}h1,h2,h3{line-height:1.2;text-wrap:balance}
h1{font-size:clamp(2.25rem,5.8vw,4.25rem);letter-spacing:-.055em;font-weight:700}
.hero p{max-width:min(53%,51ch);margin-top:16px;font-size:1.07rem}
.meta,.label{font-weight:650;color:var(--accent);font-size:.8rem;letter-spacing:.025em}
.meta{display:block;margin-bottom:12px}.label{text-transform:uppercase;letter-spacing:.13em;font-size:.72rem}
.reader{display:grid;grid-template-columns:244px minmax(0,68ch);gap:7%;padding:42px 0 60px}
aside{position:sticky;top:24px;align-self:start;max-height:calc(100vh - 48px);overflow:auto}
.toc{display:grid;margin:14px 0 22px}.toc a{display:flex;gap:12px;align-items:baseline;color:var(--text);font-size:.9rem;padding:9px 0}
.toc span{color:var(--muted);font-size:.72rem;font-variant-numeric:tabular-nums}
.toc a:hover,.toc a:hover span,.entry:hover h2{color:var(--accent)}
.tools{display:flex;flex-wrap:wrap;gap:10px 22px;border-top:1px solid var(--line);padding-top:18px;font-size:.89rem}
details{display:none}section{scroll-margin-top:26px}section+section{border-top:1px solid var(--line);margin-top:42px;padding-top:38px}
h2{font-size:1.84rem;letter-spacing:-.035em}section h2{display:flex;gap:13px;align-items:baseline}
h2 small{font-size:.9rem;font-weight:600;color:var(--accent);letter-spacing:0}
h3{margin:28px 0 9px;font-size:1.13rem;letter-spacing:-.018em;font-weight:620}
p{color:var(--text);line-height:1.76;overflow-wrap:anywhere}article{max-width:68ch}
.single{margin:40px auto 64px}.single h2{font-size:1.38rem;margin-bottom:12px}
.entry{display:flex;align-items:center;justify-content:space-between;gap:20px;padding:24px 0;border-bottom:1px solid var(--line)}
.entry h2{font-size:1.23rem;color:var(--ink);margin-bottom:6px}.entry p{font-size:.94rem}.entry span{font-size:1.35rem}
footer{border-top:1px solid var(--line);border-bottom:none;color:var(--muted);flex-wrap:wrap;padding:24px 0 40px}
@media(max-width:820px){
.shell{width:min(90%,68ch)}header{padding:16px 0}.hero{padding:34px 0 26px}.hero p{max-width:none;font-size:1rem;margin-top:12px}
svg{top:40px;width:29%;opacity:.66}.reader{display:block;padding:18px 0 42px}aside{display:none}
details{display:block;border:1px solid #3b364e;border-radius:14px;padding:0 16px;background:#1a1825;margin-bottom:30px}
summary{cursor:pointer;color:var(--accent);font-weight:600;padding:12px 0}details .toc{margin:0 0 14px}details .toc a{padding:11px 0}
h2{font-size:1.52rem}h3{margin-top:22px;font-size:1.08rem}section+section{margin-top:30px;padding-top:28px}
footer{align-items:start;flex-direction:column}.brand{font-size:1rem}}
@media(max-width:480px){svg{top:41px;width:32%;opacity:.94}.meta{font-size:.75rem}}
@media print{body,:root{background:white;color:black;--text:#222;--muted:#444;--accent:#493080}.shell{width:100%}aside,details,svg,header a,footer a{display:none}.reader{display:block}h2,h3{break-after:avoid}.hero p{max-width:none}}
</style></head><body id="top"><div class="shell">
<header><div class="brand">${logo ? `<img src="${logo}" width="34" height="34" alt="">` : ""}SoundPrint</div>
${title === "Policies" ? '<a href="/privacy">Privacy Policy</a>' : '<a href="/policies">All policies <i aria-hidden="true"></i></a>'}</header>
<main><div class="hero"><svg aria-hidden="true" viewBox="0 0 435 150"><defs><linearGradient id="ink" gradientUnits="userSpaceOnUse" x2="435"><stop stop-color="#63528c" stop-opacity=".1"/><stop offset=".53" stop-color="#c5aaff"/><stop offset="1" stop-color="#886cda" stop-opacity=".12"/></linearGradient></defs><g fill="url(#ink)">${wave}</g></svg>
${meta ? `<span class="meta">${escapeHtml(meta)}</span>` : ""}<h1>${escapeHtml(title)}</h1><p>${escapeHtml(description)}</p></div>
${content}</main>
<footer><span>Alpha Francis Tichiwangani · Zimbabwe</span><a href="mailto:soundprint.support@gmail.com">soundprint.support@gmail.com</a><a href="#top">Back to top</a></footer></div></body></html>`;
}

function legalPage(documentId) {
  const document = legalDocuments[documentId];
  if (!document) return null;
  const formatBody = body => escapeHtml(body)
    .replaceAll("soundprint.support@gmail.com", '<a href="mailto:soundprint.support@gmail.com">soundprint.support@gmail.com</a>')
    .replace(/https:\/\/(?:soundprint\.anchorstuds\.com\/(?:privacy|terms|account-deletion|data-deletion)|www\.potraz\.gov\.zw\/)/g, url => `<a href="${url}">${url}</a>`);
  const contents = documentId === "privacy" ? privacyChapters : documentId === "terms" ? termsChapters : null;
  if (!contents) {
    const body = document.sections.map(([heading, text]) =>
      `<section><h2>${escapeHtml(heading)}</h2><p>${formatBody(text)}</p></section>`).join("");
    return legalLayout(document.title, document.description, `<article class="single">${body}</article>`, "Under review");
  }
  const number = index => String(index+1).padStart(2, "0");
  const nav = `<nav class="toc" aria-label="${documentId === "terms" ? "Terms" : "Policy"} sections">${contents.map(([id,title],i) =>
    `<a href="#${id}"><span>${number(i)}</span>${title}</a>`).join("")}</nav>`;
  let offset = 0;
  const chapters = contents.map(([id,title,count],i) => {
    const items = document.sections.slice(offset,offset+count);
    offset += count;
    return `<section id="${id}"><h2><small>${number(i)}</small>${title}</h2>${items.map(([heading,text]) =>
      `<h3>${escapeHtml(heading)}</h3><p>${formatBody(text)}</p>`).join("")}</section>`;
  }).join("");
  return legalLayout(document.title, document.description, `<div class="reader">
    <aside><div class="label">On this page</div>${nav}<div class="tools"><a href="/data-deletion">Manage data <i aria-hidden="true"></i></a><a href="/account-deletion">Delete account <i aria-hidden="true"></i></a></div></aside>
    <article><details><summary>Jump to a section</summary>${nav}</details>${chapters}</article>
  </div>`, "Effective 29 December 2026");
}

function legalIndexPage() {
  const links = Object.entries(legalDocuments).map(([id, document]) =>
    `<a class="entry" href="/${id === "deletion" ? "account-deletion" : escapeHtml(id)}"><div><h2>${escapeHtml(document.title)}</h2><p>${escapeHtml(document.description)}</p></div><i aria-hidden="true"></i></a>`).join("");
  return legalLayout("Policies", "Privacy, account controls and terms for using SoundPrint.", `<nav aria-label="Policies">${links}</nav>`);
}

function responseHeaders(contentType = "text/html; charset=utf-8", supabaseUrl = null) {
  const directives = [
    "default-src 'self'", "base-uri 'none'", "object-src 'none'", "frame-ancestors 'none'",
    supabaseUrl ? "script-src 'self' 'unsafe-inline' https://esm.sh" : "script-src 'none'",
    "style-src 'self' 'unsafe-inline'",
    "img-src 'self' data:"
  ];
  if (supabaseUrl) {
    const parsed = new URL(supabaseUrl);
    directives.push(`connect-src 'self' ${parsed.origin} wss://${parsed.host}`);
  }
  return new Headers({
    "Content-Type": contentType,
    "Cache-Control": "no-store",
    "X-Content-Type-Options": "nosniff",
    "X-Frame-Options": "DENY",
    "Referrer-Policy": "no-referrer",
    "Permissions-Policy": "camera=(), microphone=(), geolocation=()",
    "Content-Security-Policy": directives.join("; ")
  });
}

function redirect(location) {
  return new Response(null, {
    status: 302,
    headers: { Location: location, "Cache-Control": "no-store" }
  });
}

export default {
  async fetch(request, env) {
    const url = new URL(request.url);

    if (url.pathname === "/") {
      return redirect(new URL("/reset-password" + url.search, url).toString());
    }
    if (url.pathname === "/auth" || url.pathname === "/auth/") {
      return redirect("soundprint://auth");
    }
    if (url.pathname === "/reset-password/") {
      return redirect(new URL("/reset-password" + url.search, url).toString());
    }
    if (url.pathname === "/policies/") {
      return redirect(new URL("/policies" + url.search, url).toString());
    }
    if (url.pathname === "/data-deletion/") {
      return redirect(new URL("/data-deletion" + url.search, url).toString());
    }
    if (url.pathname === "/account-deletion/") {
      return redirect(new URL("/account-deletion" + url.search, url).toString());
    }
    const policyPaths = {
      "/privacy": "privacy",
      "/terms": "terms",
      "/pro-terms": "pro-terms",
      "/refunds": "refunds",
      "/copyright": "copyright"
    };
    if (url.pathname === "/policies" || Object.hasOwn(policyPaths, url.pathname)) {
      if (request.method !== "GET" && request.method !== "HEAD") {
        return new Response("Method not allowed", { status: 405, headers: { Allow: "GET, HEAD", "Cache-Control": "no-store" } });
      }
      const html = url.pathname === "/policies" ? legalIndexPage() : legalPage(policyPaths[url.pathname]);
      const headers = responseHeaders();
      return new Response(request.method === "HEAD" ? null : html, { status: 200, headers });
    }
    if (url.pathname === "/account-deletion" || url.pathname === "/data-deletion") {
      if (request.method !== "GET" && request.method !== "HEAD") {
        return new Response("Method not allowed", { status: 405, headers: { Allow: "GET, HEAD", "Cache-Control": "no-store" } });
      }
      if (!env.SUPABASE_URL || !env.SUPABASE_PUBLISHABLE_KEY) {
        return new Response("Deletion is temporarily unavailable.", {
          status: 503,
          headers: responseHeaders("text/plain; charset=utf-8")
        });
      }
      const config = JSON.stringify({ url: env.SUPABASE_URL, key: env.SUPABASE_PUBLISHABLE_KEY }).replace(/</g, "\\u003c");
      const body = deletionPage(config, url.pathname === "/data-deletion");
      const headers = responseHeaders("text/html; charset=utf-8", env.SUPABASE_URL);
      return new Response(request.method === "HEAD" ? null : body, { status: 200, headers });
    }
    if (url.pathname !== "/reset-password") {
      return new Response("Not found", {
        status: 404,
        headers: { "Content-Type": "text/plain; charset=utf-8" }
      });
    }
    if (request.method !== "GET" && request.method !== "HEAD") {
      return new Response("Method not allowed", {
        status: 405,
        headers: { Allow: "GET, HEAD", "Cache-Control": "no-store" }
      });
    }
    if (!env.SUPABASE_URL || !env.SUPABASE_PUBLISHABLE_KEY) {
      return new Response("Password reset is temporarily unavailable.", {
        status: 503,
        headers: { "Content-Type": "text/plain; charset=utf-8", "Cache-Control": "no-store" }
      });
    }

    const config = JSON.stringify({
      url: env.SUPABASE_URL,
      key: env.SUPABASE_PUBLISHABLE_KEY
    }).replace(/</g, "\\u003c");
    const body = htmlTemplate.replace("__SUPABASE_CONFIG__", config);
    const supabaseOrigin = new URL(env.SUPABASE_URL).origin;
    const supabaseHost = new URL(env.SUPABASE_URL).host;
    const headers = new Headers({
      "Content-Type": "text/html; charset=utf-8",
      "Cache-Control": "no-store",
      "X-Content-Type-Options": "nosniff",
      "X-Frame-Options": "DENY",
      "Referrer-Policy": "strict-origin-when-cross-origin",
      "Permissions-Policy": "camera=(), microphone=(), geolocation=()",
      "Content-Security-Policy":
        "default-src 'self'; base-uri 'none'; object-src 'none'; frame-ancestors 'none'; " +
        "script-src 'self' 'unsafe-inline' https://esm.sh; " +
        "style-src 'self' 'unsafe-inline' https://fonts.googleapis.com; " +
        "font-src 'self' https://fonts.gstatic.com data:; " +
        "img-src 'self' data:; connect-src 'self' " + supabaseOrigin + " wss://" + supabaseHost + ";"
    });

    return new Response(request.method === "HEAD" ? null : body, {
      status: 200,
      headers
    });
  }
};
