import { createRemoteJWKSet, importPKCS8, jwtVerify, SignJWT } from "npm:jose@6.1.3";

export const packageName = "com.anchorstudios.soundprint";
export const productId = "soundprint_pro_lifetime";
const publisher = "https://androidpublisher.googleapis.com/androidpublisher/v3/applications/" + packageName;
const oauth = "https://oauth2.googleapis.com/token";
const keys = createRemoteJWKSet(new URL("https://www.googleapis.com/oauth2/v3/certs"));
let cached: { token: string; until: number } | undefined;

export async function trustedPush(token: string) {
  const email = Deno.env.get("PLAY_PUSH_EMAIL");
  const audience = Deno.env.get("SUPABASE_URL") + "/functions/v1/play-billing";
  if (!email) return false;
  const { payload } = await jwtVerify(token, keys, {
    algorithms: ["RS256"], issuer: ["https://accounts.google.com", "accounts.google.com"],
    audience, requiredClaims: ["exp", "iat"],
  });
  return payload.email_verified === true && payload.email === email;
}

async function accessToken(signal: AbortSignal) {
  if (cached && cached.until > Date.now()) return cached.token;
  const { client_email, private_key } = JSON.parse(Deno.env.get("PLAY_SERVICE_ACCOUNT_JSON") ?? "{}");
  if (!client_email || !private_key) throw Error("Play unavailable");
  const assertion = await new SignJWT({ scope: "https://www.googleapis.com/auth/androidpublisher" })
    .setProtectedHeader({ alg: "RS256" }).setIssuer(client_email).setAudience(oauth)
    .setIssuedAt().setExpirationTime("10m").sign(await importPKCS8(private_key, "RS256"));
  const response = await fetch(oauth, {
    method: "POST", signal, redirect: "error",
    body: new URLSearchParams({ grant_type: "urn:ietf:params:oauth:grant-type:jwt-bearer", assertion }),
  });
  if (!response.ok) throw Error("Play authentication failed");
  const { access_token, expires_in } = await response.json();
  if (typeof access_token !== "string" || !access_token) throw Error("No access token");
  cached = { token: access_token, until: Date.now() + (Number(expires_in) - 120) * 1000 };
  return access_token;
}

export async function play(signal: AbortSignal) {
  const headers = { Authorization: "Bearer " + await accessToken(signal), "Content-Type": "application/json" };
  const options = { signal, headers, redirect: "error" as const };
  return {
    async order(id: string) {
      const response = await fetch(publisher + "/orders/" + encodeURIComponent(id), options);
      if (!response.ok) {
        console.error("Play order lookup HTTP status", response.status);
        throw Error("Order lookup unavailable");
      }
      return await response.json();
    },
    async voids(page?: string) {
      const url = new URL(publisher + "/purchases/voidedpurchases");
      // Defaults: full voids of one-time products, last 30 days, up to 1000 per page.
      if (page) url.searchParams.set("token", page);
      const response = await fetch(url, options);
      if (!response.ok) {
        console.error("Play void list HTTP status", response.status);
        throw Error("Void list unavailable");
      }
      return await response.json();
    },
    async read(token: string) {
      const response = await fetch(publisher + "/purchases/productsv2/tokens/" + encodeURIComponent(token), options);
      if (!response.ok) throw Error("Purchase lookup failed");
      return await response.json();
    },
    async acknowledge(token: string) {
      const response = await fetch(publisher + "/purchases/products/" + productId +
        "/tokens/" + encodeURIComponent(token) + ":acknowledge", { ...options, method: "POST", body: "{}" });
      if (!response.ok) throw Error("Acknowledgement failed");
    },
  };
}
