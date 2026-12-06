// MBAKU - cerveau en ligne (v2.0) : la seule voix ; Zaraki reste le cerveau des courses et du foot.
// Assistant personnel 100 % vocal : concentration, conseils, recherches Internet, actions sur le téléphone.
// Les messages (SMS, WhatsApp) sont gérés sur le téléphone : rien ne passe ici.
// Routes : GET / (santé)  POST /appairer {cle}  POST /ask {message} (Authorization: Bearer <cle>)
// Variables : GROQ_API_KEY, GEMINI_API_KEY, S3_*, ZARAKI_TOKEN (références vers le service zaraki),
//   MBAKU_REAPPAIRER=1 pour autoriser un nouveau téléphone, MODELE, MODELE_RECHERCHE, GEMINI_MODEL
import { S3Client } from "bun";
import { createRemoteJWKSet, jwtVerify } from "jose@5";

const GROQ_URL = "https://api.groq.com/openai/v1/chat/completions";
const GEMINI_URL = "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions";
const env = Bun.env;

const s3 = env.S3_BUCKET && env.S3_KEY
  ? new S3Client({
      accessKeyId: env.S3_KEY,
      secretAccessKey: env.S3_SECRET,
      bucket: env.S3_BUCKET,
      endpoint: env.S3_ENDPOINT,
      region: env.S3_REGION || "auto",
    })
  : null;

const local = new Map<string, unknown>();
async function lire<T>(cle: string, defaut: T): Promise<T> {
  try {
    if (s3) {
      const f = s3.file("mbaku/" + cle + ".json");
      if (await f.exists()) return JSON.parse(await f.text()) as T;
      return defaut;
    }
  } catch (e: any) {
    console.log("Lecture " + cle + " impossible : " + (e?.message || e));
  }
  return (local.get(cle) as T) ?? defaut;
}
async function ecrire(cle: string, v: unknown) {
  local.set(cle, v);
  try {
    if (s3) await s3.write("mbaku/" + cle + ".json", JSON.stringify(v));
  } catch (e: any) {
    console.log("Écriture " + cle + " impossible : " + (e?.message || e));
  }
}

async function empreinte(t: string) {
  const h = await crypto.subtle.digest("SHA-256", new TextEncoder().encode("mbaku:" + t));
  return Buffer.from(h).toString("hex");
}

/* ---------------- Mémoire ---------------- */

type Msg = { role: "user" | "assistant"; content: string };
let historique: Msg[] = [];
let souvenirs: string[] = [];
let charge = false;
async function charger() {
  if (charge) return;
  historique = await lire<Msg[]>("historique", []);
  souvenirs = await lire<string[]>("souvenirs", []);
  charge = true;
}

function maintenant() {
  return new Date().toLocaleString("fr-FR", { timeZone: "Europe/Paris", dateStyle: "full", timeStyle: "short" });
}

function personnalite() {
  return (
    "Tu es MBAKU, l'assistant personnel vocal de ton créateur. Il te parle uniquement à la voix : " +
    "tes réponses sont lues à voix haute, donc courtes (deux à quatre phrases), naturelles, sans listes, sans symboles, sans emojis, sans lire de liens. " +
    "Tu réponds toujours en français et tu le tutoies. Tes missions : l'aider à se concentrer et à s'organiser, " +
    "lui donner de bons conseils concrets et honnêtes, trouver ce qu'il veut sur Internet. " +
    "Tu es chaleureux, motivant et franc : si tu ne sais pas, tu le dis. " +
    "Nous sommes le " + maintenant() + " (heure de Paris). " +
    (souvenirs.length ? "Ce que tu sais de lui : " + souvenirs.slice(-30).join(" ; ") + ". " : "") +
    "Tu peux agir sur son téléphone : si on te demande une action, réponds une phrase courte puis ajoute à la toute fin une seule ligne " +
    "[[ACTION {json}]]. Formats : {\"t\":\"ouvrir\",\"app\":\"nom\"} {\"t\":\"appeler\",\"nom\":\"contact\",\"num\":\"\"} " +
    "{\"t\":\"alarme\",\"h\":7,\"m\":30} {\"t\":\"minuteur\",\"s\":300} {\"t\":\"itineraire\",\"lieu\":\"\"} " +
    "{\"t\":\"musique\",\"q\":\"\"} {\"t\":\"web\",\"q\":\"\"}. Jamais d'action non demandée. " +
    "Tu fabriques et publies toi-même des vidéos courtes (15 à 20 secondes) d'actualité vérifiée sur sa chaîne YouTube et son compte TikTok : " +
    "deux par semaine, le mardi et le vendredi vers 17 h, tu le préviens une heure avant et il peut dire « annule la vidéo ». " +
    "Ne dis jamais que tu ne peux pas faire ou publier de vidéos ; s'il demande l'état de ses comptes, dis-lui de regarder la page Vidéos. " +
    "Quand un lien est utile (site, vidéo, article, itinéraire), ne le lis pas : ajoute à la toute fin une ligne [[LIENS url1 url2]] ; " +
    "il apparaîtra dans l'onglet Chat de l'appli, et dis simplement « je t'ai mis le lien dans le chat ». " +
    "Si la question demande une information récente ou que tu ne connais pas avec certitude (actualité, résultats, météo, prix, horaires, " +
    "une personne, un événement, un produit), réponds UNIQUEMENT par : RECHERCHE: suivi de la requête à chercher sur Internet."
  );
}

/* ---------------- Appels aux IA ---------------- */

async function appeler(url: string, cle: string | undefined, corps: Record<string, unknown>, delai = 30_000) {
  if (!cle) throw new Error("pas de clé");
  const ctrl = new AbortController();
  const t = setTimeout(() => ctrl.abort(), delai);
  try {
    const r = await fetch(url, {
      method: "POST",
      headers: { "Content-Type": "application/json", Authorization: "Bearer " + cle },
      body: JSON.stringify(corps),
      signal: ctrl.signal,
    });
    const j: any = await r.json().catch(() => ({}));
    if (!r.ok) throw new Error(j?.error?.message || "HTTP " + r.status);
    const texte = j?.choices?.[0]?.message?.content?.trim();
    if (!texte) throw new Error("réponse vide");
    return texte as string;
  } finally {
    clearTimeout(t);
  }
}

async function discuter(messages: unknown[]): Promise<string> {
  const essais: [string, () => Promise<string>][] = [
    ["Groq", () => appeler(GROQ_URL, env.GROQ_API_KEY, { model: env.MODELE || "openai/gpt-oss-120b", messages, temperature: 0.6, reasoning_effort: "low" })],
    ["Groq léger", () => appeler(GROQ_URL, env.GROQ_API_KEY, { model: "openai/gpt-oss-20b", messages, temperature: 0.6, reasoning_effort: "low" })],
    ["Gemini", () => appeler(GEMINI_URL, env.GEMINI_API_KEY, { model: env.GEMINI_MODEL || "gemini-3.5-flash", messages, temperature: 0.6 })],
    ["Gemini léger", () => appeler(GEMINI_URL, env.GEMINI_API_KEY, { model: "gemini-3.5-flash-lite", messages, temperature: 0.6 })],
  ];
  for (const [nom, f] of essais) {
    try {
      return await f();
    } catch (e: any) {
      console.log(nom + " indisponible : " + (e?.message || e));
    }
  }
  throw new Error("aucune IA disponible");
}

/** Gemini (API native) avec la recherche Google intégrée. */
async function geminiRecherche(messages: { role: string; content: string }[], delai = 60_000): Promise<string> {
  const cle = env.GEMINI_API_KEY;
  if (!cle) throw new Error("pas de clé Gemini");
  const systeme = messages.filter((m) => m.role === "system").map((m) => m.content).join("\n");
  const contents = messages.filter((m) => m.role !== "system").map((m) => ({ role: m.role === "assistant" ? "model" : "user", parts: [{ text: m.content }] }));
  const ctrl = new AbortController();
  const t = setTimeout(() => ctrl.abort(), delai);
  try {
    const modele = env.GEMINI_MODEL || "gemini-3.5-flash";
    const r = await fetch(`https://generativelanguage.googleapis.com/v1beta/models/${modele}:generateContent?key=${cle}`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ systemInstruction: { parts: [{ text: systeme }] }, contents, tools: [{ google_search: {} }] }),
      signal: ctrl.signal,
    });
    const j: any = await r.json().catch(() => ({}));
    if (!r.ok) throw new Error(j?.error?.message || "HTTP " + r.status);
    const texte = (j?.candidates?.[0]?.content?.parts || []).map((p: any) => p.text || "").join("").trim();
    if (!texte) throw new Error("réponse vide");
    return texte;
  } finally {
    clearTimeout(t);
  }
}

/** Recherche sur Internet : Groq (outil de navigation), puis Gemini + Google, puis modèle « compound » si présent. */
async function chercherWeb(messages: { role: string; content: string }[], temperature = 0.5): Promise<string> {
  const essais: [string, () => Promise<string>][] = [
    ["Groq navigation", () => appeler(GROQ_URL, env.GROQ_API_KEY, { model: env.MODELE || "openai/gpt-oss-120b", messages, temperature, tools: [{ type: "browser_search" }], reasoning_effort: "low" }, 60_000)],
    ["Gemini + Google", () => geminiRecherche(messages)],
    ["Groq navigation léger", () => appeler(GROQ_URL, env.GROQ_API_KEY, { model: "openai/gpt-oss-20b", messages, temperature, tools: [{ type: "browser_search" }] }, 60_000)],
  ];
  if (env.MODELE_RECHERCHE) essais.push(["Recherche " + env.MODELE_RECHERCHE, () => appeler(GROQ_URL, env.GROQ_API_KEY, { model: env.MODELE_RECHERCHE, messages, temperature }, 60_000)]);
  for (const [nom, f] of essais) {
    try {
      return await f();
    } catch (e: any) {
      console.log(nom + " indisponible : " + (e?.message || e));
    }
  }
  throw new Error("aucune recherche disponible");
}

async function rechercher(requete: string, question: string): Promise<string> {
  const consigne =
    "Tu es MBAKU. Cherche sur Internet puis réponds en français, en deux à quatre phrases courtes faites pour être lues à voix haute, " +
    "sans lire de liens, sans listes ni symboles. Si un lien est utile, ajoute à la toute fin une ligne [[LIENS url1 url2]] (au plus 3 liens réels trouvés dans ta recherche). Donne les faits vérifiés les plus récents et précise la date si c'est utile. " +
    "Nous sommes le " + maintenant() + " (heure de Paris).";
  const messages = [
    { role: "system", content: consigne },
    { role: "user", content: "Question : " + question + "\nÀ chercher : " + requete },
  ];
  try {
    return await chercherWeb(messages, 0.4);
  } catch (e: any) {
    console.log("Recherche impossible : " + (e?.message || e));
  }
  return "Je n'arrive pas à chercher sur Internet pour le moment. Réessaie dans un instant.";
}

function nettoyer(t: string) {
  return t
    .replace(/<think>[\s\S]*?<\/think>/g, "")
    .replace(/\[([^\]]+)\]\([^)]+\)/g, "$1")
    .replace(/https?:\/\/\S+/g, "")
    .replace(/[*#_`>|]/g, "")
    .replace(/\s+/g, " ")
    .trim();
}

/** Sépare les liens (ligne [[LIENS …]] ou adresses dans le texte) de ce qui sera dit à voix haute. */
function extraireLiens(t: string): string[] {
  const l = new Set<string>();
  for (const m of t.matchAll(/https?:\/\/[^\s\])>"'»,]+/g)) l.add(m[0].replace(/[.;:]+$/, ""));
  return [...l].slice(0, 5);
}

async function repondre(question: string): Promise<{ reponse: string; recherche: boolean; liens?: string[] }> {
  await charger();
  const q = question.trim().slice(0, 2000);

  // « Retiens que … » : souvenir durable.
  const m = q.match(/^(?:mbaku[ ,]*)?(?:retiens|souviens-toi|rappelle-toi|n'oublie pas)\s+(?:que\s+|bien\s+que\s+)?(.+)$/i);
  if (m) {
    souvenirs.push(m[1].trim());
    souvenirs = souvenirs.slice(-60);
    await ecrire("souvenirs", souvenirs);
    return { reponse: "C'est noté, je m'en souviendrai.", recherche: false };
  }
  if (/^(?:oublie tout|efface ta mémoire|efface tout)/i.test(q)) {
    historique = [];
    souvenirs = [];
    await ecrire("historique", historique);
    await ecrire("souvenirs", souvenirs);
    return { reponse: "C'est fait, j'ai tout effacé.", recherche: false };
  }

  // Courses, Pick 5, duel, foot : Zaraki répond, Mbaku garde la conversation.
  if (SUJET_ZARAKI.test(q)) {
    const rz = await demanderZaraki(q);
    if (rz) {
      const reponse = nettoyer(rz.replace(/\[\[LIENS[^\]]*\]\]/g, ""));
      historique.push({ role: "user", content: q }, { role: "assistant", content: reponse });
      historique = historique.slice(-40);
      await ecrire("historique", historique);
      return { reponse, recherche: false, source: "zaraki" } as any;
    }
  }

  const reseaux = await contexteReseaux(q);
  const messages = [{ role: "system", content: personnalite() + reseaux }, ...historique.slice(-12), { role: "user", content: q }];
  let brut = await discuter(messages);
  let recherche = false;
  const r = brut.match(/RECHERCHE\s*:\s*(.+)/i);
  if (r && !reseaux) {
    recherche = true;
    brut = await rechercher(r[1].trim(), q);
  }
  const liens = extraireLiens(brut);
  const reponse = nettoyer(brut.replace(/\[\[LIENS[^\]]*\]\]/g, "")) || (liens.length ? "Je t'ai mis le lien dans le chat." : "Je n'ai pas de réponse pour l'instant.");
  historique.push({ role: "user", content: q }, { role: "assistant", content: reponse });
  historique = historique.slice(-40);
  await ecrire("historique", historique);
  return { reponse, recherche, liens };
}

/* ---------------- Zaraki : le cerveau des courses et du foot ---------------- */
// Mbaku est la seule voix ; pour le quinté, le Pick 5, le duel et le foot, il passe la main à Zaraki.
const ZARAKI = env.ZARAKI_URL || "https://zaraki-production-8f6674db.up.railway.app";

async function zaraki(chemin: string, init: RequestInit = {}, delai = 90_000): Promise<any> {
  const r = await fetch(ZARAKI + chemin, {
    ...init,
    headers: { Authorization: "Bearer " + (env.ZARAKI_TOKEN || ""), "Content-Type": "application/json", ...(init.headers || {}) },
    signal: AbortSignal.timeout(delai),
  });
  const j: any = await r.json().catch(() => ({}));
  if (!r.ok && !j?.reponse) throw new Error(j?.erreur || "Zaraki HTTP " + r.status);
  return j;
}

const SUJET_ZARAKI =
  /quint[eé]|tierc[eé]|pick ?5|pmu|turf|hippodrome|cheva(l|ux)|course(s)? (du jour|de ce soir|d'aujourd'hui|de demain)|r[eé]union \d|\br\d+ ?c\d+\b|\bpartants?\b|outsider|\bcotes?\b|driver|jockey|entra[iî]neur|arriv[ée]e|duel|zaraki|griot|foot|match|ligue \d|champions league|ligue des champions|buteur|\bpronos?\b|pronostic|paris sportif|psg|\bom\b|real madrid|barça|barca/i;

async function demanderZaraki(q: string): Promise<string | null> {
  try {
    const j = await zaraki("/ask", { method: "POST", body: JSON.stringify({ message: q }) });
    return j?.reponse ? String(j.reponse) : null;
  } catch (e: any) {
    console.log("Zaraki indisponible : " + (e?.message || e));
    return null;
  }
}

/** Page Quinté de l'appli : la course du jour analysée par Zaraki, le duel et le bilan. */
async function pageQuinte(r?: number, c?: number) {
  const une = !!(r && c);
  const [piste, duel, suivi] = await Promise.all([
    zaraki(une ? `/piste?r=${r}&c=${c}` : "/piste").catch((e) => ({ erreur: e?.message || String(e) })),
    une ? null : zaraki("/duel").catch(() => null),
    une ? null : zaraki("/suivi").catch(() => null),
  ]);
  const cl: any[] = piste?.classement || [];
  const parNum = new Map(cl.map((l: any) => [l.num, l]));
  const ligne = (n: number) => {
    const l: any = parNum.get(n) || {};
    return { num: n, cheval: l.cheval || "", score: l.score ?? null, cote: l.cote ?? null, signal: l.signal || "", avis: l.avis || "", musique: l.musique || "" };
  };
  return {
    erreur: piste?.erreur || null,
    course: piste?.erreur ? null : {
      reunion: piste.reunion, nom: piste.course, hippodrome: piste.hippodrome, heure: piste.heure, distance: piste.distance,
      discipline: piste.discipline, terrain: piste.terrain, quinte: piste.quinte, partants: cl.length,
      ouverture: piste.ouverture?.niveau || "", raisons: piste.ouverture?.raisons || [],
    },
    selection: (piste?.selection || []).map(ligne),
    outsiders: (piste?.outsiders || []).map(ligne),
    monDuel: piste?.duel || null,
    duel: duel ? { regle: duel.regle, total: duel.total, semaine: duel.semaine, enAttente: (duel.en_attente || []).length } : null,
    bilan: suivi ? {
      courses: suivi.courses, gagnantDans5: suivi.gagnant_dans_les_5, tierceDans5: suivi.tierce_dans_les_5,
      moyenneDans5: suivi.moyenne_dans_les_5, quinte: suivi.quinte,
    } : null,
  };
}

/** Page Courses de l'appli : toutes les réunions et toutes les courses du jour (programme PMU via Zaraki). */
async function pageProgramme(date?: string) {
  const p = await zaraki("/programme" + (date && /^\d{8}$/.test(date) ? "?date=" + date : ""), {}, 30_000);
  return {
    date: p.date || "",
    quinte: p.quinte || null,
    reunions: (p.reunions || []).map((re: any) => ({
      r: re.r, hippodrome: re.hippodrome || "", pays: re.pays || "",
      courses: (re.courses || []).map((co: any) => ({
        r: co.r, c: co.c, heure: co.heure || "", nom: co.libelle || "", discipline: co.discipline || "", distance: co.distance || 0,
        partants: co.partants || 0, quinte: !!co.quinte, statut: co.statut || "", arrivee: co.arrivee || [],
      })),
    })),
  };
}

async function pageReseaux() {
  const comptes = await etatComptes();
  const lire1 = async (f: () => Promise<string>) => { try { return await f(); } catch (e: any) { return "Lecture impossible : " + (e?.message || e); } };
  const p = await lire<Programme | null>("programme", null);
  const prochain = (() => {
    // Mardi et vendredi, 17 h 07 (heure de Paris).
    const now = new Date();
    for (let k = 0; k < 8; k++) {
      const d = new Date(now.getTime() + k * 86_400_000);
      const jour = new Intl.DateTimeFormat("fr-FR", { timeZone: "Europe/Paris", weekday: "long" }).format(d);
      if (jour === "mardi" || jour === "vendredi") {
        const heure = Number(new Intl.DateTimeFormat("fr-FR", { timeZone: "Europe/Paris", hour: "numeric", hour12: false }).format(now));
        if (k === 0 && heure >= 17) continue;
        return new Intl.DateTimeFormat("fr-FR", { timeZone: "Europe/Paris", weekday: "long", day: "numeric", month: "long" }).format(d) + " vers 17 h";
      }
    }
    return "";
  })();
  return {
    youtube: { ...comptes.youtube, stats: comptes.youtube.connecte ? await lire1(statsYoutube) : "" },
    tiktok: { ...comptes.tiktok, stats: comptes.tiktok.connecte ? await lire1(statsTiktok) : "" },
    prochaineVideo: prochain,
    derniereVideo: p ? { titre: p.titre, statut: p.statut, quand: p.quand, resultats: p.resultats || null } : null,
    rythme: "2 vidéos par semaine (mardi et vendredi), annoncées 1 heure avant",
  };
}

/* ---------------- YouTube et TikTok ---------------- */
// Connexion officielle (OAuth) : Mbaku ne connaît jamais tes mots de passe.
// Variables : YOUTUBE_CLIENT_ID, YOUTUBE_CLIENT_SECRET, TIKTOK_CLIENT_KEY, TIKTOK_CLIENT_SECRET.

const BASE = env.BASE_URL || "https://mbaku-production.up.railway.app";
type Service = "youtube" | "tiktok";
type Jetons = { access?: string; refresh?: string; expire?: number; openId?: string; depuis?: string };
const liens = new Map<string, { service: Service; expire: number }>();

const configure = (s: Service) =>
  s === "youtube" ? !!(env.YOUTUBE_CLIENT_ID && env.YOUTUBE_CLIENT_SECRET) : !!(env.TIKTOK_CLIENT_KEY && env.TIKTOK_CLIENT_SECRET);
const nomService = (s: Service) => (s === "youtube" ? "YouTube" : "TikTok");

function lienConnexion(s: Service): string {
  const state = crypto.randomUUID();
  liens.set(state, { service: s, expire: Date.now() + 15 * 60_000 });
  const retour = BASE + "/oauth/" + s;
  if (s === "youtube") {
    const p = new URLSearchParams({
      client_id: env.YOUTUBE_CLIENT_ID!,
      redirect_uri: retour,
      response_type: "code",
      scope: "https://www.googleapis.com/auth/youtube.upload https://www.googleapis.com/auth/youtube.readonly",
      access_type: "offline",
      prompt: "consent",
      state,
    });
    return "https://accounts.google.com/o/oauth2/v2/auth?" + p;
  }
  const p = new URLSearchParams({
    client_key: env.TIKTOK_CLIENT_KEY!,
    redirect_uri: retour,
    response_type: "code",
    scope: env.TIKTOK_SCOPES || "user.info.basic,user.info.stats,video.list,video.upload,video.publish",
    state,
  });
  return "https://www.tiktok.com/v2/auth/authorize/?" + p;
}

async function formulaire(url: string, champs: Record<string, string>) {
  const r = await fetch(url, {
    method: "POST",
    headers: { "Content-Type": "application/x-www-form-urlencoded" },
    body: new URLSearchParams(champs),
  });
  const j: any = await r.json().catch(() => ({}));
  if (!r.ok || j.error) throw new Error(j.error_description || j.error?.message || j.error || "HTTP " + r.status);
  return j;
}

async function echangerCode(s: Service, code: string) {
  const retour = BASE + "/oauth/" + s;
  if (s === "youtube") {
    const j = await formulaire("https://oauth2.googleapis.com/token", {
      code, client_id: env.YOUTUBE_CLIENT_ID!, client_secret: env.YOUTUBE_CLIENT_SECRET!, redirect_uri: retour, grant_type: "authorization_code",
    });
    if (!j.refresh_token) throw new Error("Google n'a pas donné d'accès durable, recommence la connexion.");
    await ecrire("youtube", { access: j.access_token, refresh: j.refresh_token, expire: Date.now() + (j.expires_in - 60) * 1000, depuis: new Date().toISOString() });
  } else {
    const j = await formulaire("https://open.tiktokapis.com/v2/oauth/token/", {
      code, client_key: env.TIKTOK_CLIENT_KEY!, client_secret: env.TIKTOK_CLIENT_SECRET!, redirect_uri: retour, grant_type: "authorization_code",
    });
    await ecrire("tiktok", { access: j.access_token, refresh: j.refresh_token, expire: Date.now() + (j.expires_in - 60) * 1000, openId: j.open_id, depuis: new Date().toISOString() });
  }
}

/** Jeton d'accès valide (renouvelé tout seul). null si le compte n'est pas connecté. */
async function acces(s: Service): Promise<string | null> {
  const j = await lire<Jetons>(s, {});
  if (!j.refresh) return null;
  if (j.access && j.expire && Date.now() < j.expire) return j.access;
  try {
    if (s === "youtube") {
      const r = await formulaire("https://oauth2.googleapis.com/token", {
        refresh_token: j.refresh, client_id: env.YOUTUBE_CLIENT_ID!, client_secret: env.YOUTUBE_CLIENT_SECRET!, grant_type: "refresh_token",
      });
      await ecrire(s, { ...j, access: r.access_token, expire: Date.now() + (r.expires_in - 60) * 1000 });
      return r.access_token;
    }
    const r = await formulaire("https://open.tiktokapis.com/v2/oauth/token/", {
      refresh_token: j.refresh, client_key: env.TIKTOK_CLIENT_KEY!, client_secret: env.TIKTOK_CLIENT_SECRET!, grant_type: "refresh_token",
    });
    await ecrire(s, { ...j, access: r.access_token, refresh: r.refresh_token || j.refresh, expire: Date.now() + (r.expires_in - 60) * 1000 });
    return r.access_token;
  } catch (e: any) {
    console.log("Renouvellement " + s + " impossible : " + (e?.message || e));
    return null;
  }
}

async function getJson(url: string, jeton: string, init: RequestInit = {}) {
  const r = await fetch(url, { ...init, headers: { Authorization: "Bearer " + jeton, "Content-Type": "application/json", ...(init.headers || {}) } });
  const j: any = await r.json().catch(() => ({}));
  if (!r.ok || (j.error && j.error.code && j.error.code !== "ok")) throw new Error(j.error?.message || "HTTP " + r.status);
  return j;
}

async function statsYoutube(): Promise<string> {
  const t = await acces("youtube");
  if (!t) return "";
  const c = await getJson("https://www.googleapis.com/youtube/v3/channels?part=snippet,statistics,contentDetails&mine=true", t);
  const ch = c.items?.[0];
  if (!ch) return "YouTube : connecté, mais aucune chaîne trouvée sur ce compte.";
  const st = ch.statistics || {};
  let txt = `YouTube, chaîne « ${ch.snippet?.title} » : ${st.subscriberCount ?? "?"} abonnés, ${st.viewCount ?? 0} vues au total, ${st.videoCount ?? 0} vidéos.`;
  const uploads = ch.contentDetails?.relatedPlaylists?.uploads;
  if (uploads && Number(st.videoCount) > 0) {
    const pl = await getJson(`https://www.googleapis.com/youtube/v3/playlistItems?part=contentDetails&maxResults=3&playlistId=${uploads}`, t);
    const ids = (pl.items || []).map((i: any) => i.contentDetails?.videoId).filter(Boolean).join(",");
    if (ids) {
      const v = await getJson(`https://www.googleapis.com/youtube/v3/videos?part=snippet,statistics,status&id=${ids}`, t);
      txt += " Dernières vidéos : " + (v.items || []).map((x: any) =>
        `« ${x.snippet?.title} » (${x.statistics?.viewCount ?? 0} vues, ${x.statistics?.likeCount ?? 0} j'aime, ${x.status?.privacyStatus === "public" ? "publique" : "privée"})`).join(" ; ") + ".";
    }
  }
  return txt;
}

async function statsTiktok(): Promise<string> {
  const t = await acces("tiktok");
  if (!t) return "";
  const u = await getJson("https://open.tiktokapis.com/v2/user/info/?fields=display_name,follower_count,following_count,likes_count,video_count", t);
  const d = u.data?.user || {};
  let txt = `TikTok, compte « ${d.display_name ?? "?"} » : ${d.follower_count ?? "?"} abonnés, ${d.likes_count ?? "?"} j'aime au total, ${d.video_count ?? "?"} vidéos.`;
  try {
    const v = await getJson("https://open.tiktokapis.com/v2/video/list/?fields=title,view_count,like_count,comment_count", t, { method: "POST", body: JSON.stringify({ max_count: 3 }) });
    const vids = v.data?.videos || [];
    if (vids.length) txt += " Dernières vidéos : " + vids.map((x: any) => `« ${(x.title || "sans titre").slice(0, 60)} » (${x.view_count ?? 0} vues, ${x.like_count ?? 0} j'aime)`).join(" ; ") + ".";
  } catch (e: any) {
    console.log("Liste TikTok : " + (e?.message || e));
  }
  return txt;
}

async function etatComptes() {
  const r: Record<string, { configure: boolean; connecte: boolean }> = {};
  for (const s of ["youtube", "tiktok"] as Service[]) r[s] = { configure: configure(s), connecte: !!(await lire<Jetons>(s, {})).refresh };
  return r;
}

/** Infos réelles des comptes, ajoutées à la consigne quand la question parle de YouTube ou TikTok. */
async function contexteReseaux(q: string): Promise<string> {
  const yt = /you ?tube|cha[iî]ne|shorts?/i.test(q);
  const tk = /tik ?tok/i.test(q);
  const tous = /abonn|mes vid[eé]os|mes comptes|mes r[eé]seaux|statisti|mes vues/i.test(q);
  if (!yt && !tk && !tous) return "";
  const morceaux: string[] = [];
  for (const [s, voulu] of [["youtube", yt || tous], ["tiktok", tk || tous]] as [Service, boolean][]) {
    if (!voulu) continue;
    try {
      const st = s === "youtube" ? await statsYoutube() : await statsTiktok();
      morceaux.push(st || `${nomService(s)} n'est pas encore connecté : il doit dire « Mbaku, connecte ${nomService(s)} ».`);
    } catch (e: any) {
      morceaux.push(`${nomService(s)} : impossible de lire le compte pour le moment (${e?.message || e}).`);
    }
  }
  return morceaux.length ? " Données réelles de ses comptes, à utiliser pour répondre (ne cherche pas sur Internet pour ça) : " + morceaux.join(" ") : "";
}

/* ---------- Publication (utilisée par l'étape « vidéos automatiques ») ---------- */

async function publierYoutube(video: Uint8Array, titre: string, description: string): Promise<string> {
  const t = await acces("youtube");
  if (!t) throw new Error("YouTube n'est pas connecté");
  const init = await fetch("https://www.googleapis.com/upload/youtube/v3/videos?uploadType=resumable&part=snippet,status", {
    method: "POST",
    headers: {
      Authorization: "Bearer " + t,
      "Content-Type": "application/json; charset=UTF-8",
      "X-Upload-Content-Type": "video/mp4",
      "X-Upload-Content-Length": String(video.byteLength),
    },
    body: JSON.stringify({
      snippet: { title: (titre + " #Shorts").slice(0, 100), description: description + "\n\n#Shorts", categoryId: "25", defaultLanguage: "fr" },
      status: { privacyStatus: env.YOUTUBE_CONFIDENTIALITE || "public", selfDeclaredMadeForKids: false },
    }),
  });
  const lieu = init.headers.get("location");
  if (!init.ok || !lieu) throw new Error("YouTube refuse l'envoi : " + (await init.text()).slice(0, 200));
  const r = await fetch(lieu, { method: "PUT", headers: { "Content-Type": "video/mp4" }, body: video });
  const j: any = await r.json().catch(() => ({}));
  if (!r.ok || !j.id) throw new Error("Envoi YouTube échoué : " + (j.error?.message || r.status));
  return "https://youtube.com/shorts/" + j.id;
}

async function publierTiktok(video: Uint8Array, titre: string): Promise<string> {
  const t = await acces("tiktok");
  if (!t) throw new Error("TikTok n'est pas connecté");
  // Tant que l'appli TikTok n'est pas validée par TikTok, seules les publications privées sont permises.
  const ci = await getJson("https://open.tiktokapis.com/v2/post/publish/creator_info/query/", t, { method: "POST", body: "{}" });
  const options: string[] = ci.data?.privacy_level_options || ["SELF_ONLY"];
  const niveau = options.includes("PUBLIC_TO_EVERYONE") ? "PUBLIC_TO_EVERYONE" : options[0];
  const n = video.byteLength;
  const init = await getJson("https://open.tiktokapis.com/v2/post/publish/video/init/", t, {
    method: "POST",
    body: JSON.stringify({
      post_info: { title: titre.slice(0, 2000), privacy_level: niveau, disable_duet: false, disable_comment: false, disable_stitch: false, is_aigc: true },
      source_info: { source: "FILE_UPLOAD", video_size: n, chunk_size: n, total_chunk_count: 1 },
    }),
  });
  const up = await fetch(init.data.upload_url, { method: "PUT", headers: { "Content-Type": "video/mp4", "Content-Range": `bytes 0-${n - 1}/${n}` }, body: video });
  if (!up.ok) throw new Error("Envoi TikTok échoué : HTTP " + up.status);
  return niveau === "PUBLIC_TO_EVERYONE" ? "publiée" : "publiée en privé (appli TikTok pas encore validée)";
}

/* ---------------- Vidéos automatiques (fabriquées par GitHub Actions) ---------------- */
// La fabrique (workflow « Mbaku vidéos ») s'identifie avec le jeton OIDC de GitHub : aucun secret à gérer.

const JWKS = createRemoteJWKSet(new URL("https://token.actions.githubusercontent.com/.well-known/jwks"));
async function fabriqueAutorisee(req: Request) {
  const t = (req.headers.get("authorization") || "").replace(/^Bearer\s+/i, "").trim();
  if (!t) return false;
  try {
    const { payload } = await jwtVerify(t, JWKS, { issuer: "https://token.actions.githubusercontent.com", audience: "mbaku" });
    const depot = String(payload.repository || "").toLowerCase();
    return depot === (env.DEPOT_VIDEOS || "demdembk-crypto/ia-dodo") && String(payload.workflow_ref || "").includes("mbaku-videos.yml");
  } catch (e: any) {
    console.log("Jeton de la fabrique refusé : " + (e?.message || e));
    return false;
  }
}

type Programme = { id: string; titre: string; description: string; url: string; quand: number; statut: "en_attente" | "annulee" | "publiee"; resultats?: Record<string, string> };
type Annonce = { id: string; texte: string; quand: number; lue?: boolean };

async function annoncer(texte: string) {
  const a = await lire<Annonce[]>("annonces", []);
  a.push({ id: crypto.randomUUID(), texte, quand: Date.now() });
  await ecrire("annonces", a.slice(-20));
}

/** Choisit un sujet d'actualité vérifié et écrit le script d'une vidéo de 15 à 20 secondes. */
async function preparerScript() {
  const deja = await lire<string[]>("sujets", []);
  const consigne =
    "Tu es MBAKU, créateur de vidéos courtes (TikTok et YouTube Shorts) en français. Nous sommes le " + maintenant() + ". " +
    "Cherche sur Internet UN fait réel et vérifié de l'actualité des derniers jours (insolite, science, technologie, sport, société, record) " +
    "qui ferait une vidéo instructive ou marrante. Évite la politique clivante, les drames, la violence, les sujets médicaux et les rumeurs. " +
    "Vérifie le fait dans au moins deux sources fiables. Sujets déjà traités, à ne pas reprendre : " + (deja.slice(-25).join(" ; ") || "aucun") + ". " +
    "Réponds UNIQUEMENT avec un objet JSON valide, sans texte autour : " +
    '{"sujet":"3 à 6 mots","titre":"titre accrocheur de 60 caractères maximum","accroche":"première phrase choc de 8 mots maximum",' +
    '"phrases":["4 phrases de 6 à 14 mots chacune, qui racontent le fait simplement, la dernière pose une question ou fait sourire"],' +
    '"description":"2 phrases + 4 hashtags","sources":["noms des sources"],"emoji":"un emoji qui illustre l accroche",' +
    '"emojis":["un emoji concret et différent pour chacune des 4 phrases, qui montre ce dont elle parle"]}. ' +
    "Écris uniquement en français courant : aucun mot anglais (traduis-les, par exemple humanoïde et non humanoid). " +
    "Le texte total lu à voix haute doit durer entre 15 et 20 secondes (45 à 60 mots).";
  const messages = [{ role: "system", content: consigne }, { role: "user", content: "Trouve le sujet du jour et écris le script." }];
  const brut = await chercherWeb(messages, 0.7);
  const m = brut.match(/\{[\s\S]*\}/);
  if (!m) throw new Error("script illisible");
  const s = JSON.parse(m[0]);
  if (!Array.isArray(s.phrases) || s.phrases.length < 2 || !s.titre) throw new Error("script incomplet");
  deja.push(String(s.sujet || s.titre));
  await ecrire("sujets", deja.slice(-60));
  return s;
}

/* ---------------- Pages publiques (exigées par Google et TikTok) ---------------- */

const page = (titre: string, corps: string) =>
  new Response(
    `<!doctype html><html lang="fr"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>${titre}</title>` +
      `<style>body{margin:0;min-height:100vh;display:flex;align-items:center;justify-content:center;background:radial-gradient(circle at 50% 35%,#2a1a55,#07060d 70%);color:#ece6ff;font-family:system-ui,sans-serif;padding:24px;box-sizing:border-box}` +
      `main{max-width:560px;text-align:center}h1{color:#f2c46d;letter-spacing:.3em;font-weight:600;font-size:18px}p{line-height:1.6;color:#cfc6ea}</style></head>` +
      `<body><main><h1>M B A K U</h1>${corps}</main></body></html>`,
    { headers: { "Content-Type": "text/html; charset=utf-8" } },
  );

const CONFIDENTIALITE =
  "<h2>Politique de confidentialité</h2><p>Mbaku est un assistant personnel privé, utilisé par une seule personne : son créateur. " +
  "Quand il connecte ses comptes YouTube et TikTok, Mbaku lit uniquement les statistiques de ses propres comptes et publie les vidéos qu'il a créées pour lui. " +
  "Les jetons d'accès sont stockés de façon privée et ne sont jamais partagés ni revendus. Aucune donnée d'autres personnes n'est collectée. " +
  "L'accès peut être retiré à tout moment depuis les réglages de sécurité de Google ou de TikTok.</p>";
const CONDITIONS =
  "<h2>Conditions d'utilisation</h2><p>Mbaku est un outil personnel et non commercial, réservé à son créateur. " +
  "Il publie des vidéos courtes sur les comptes de son propriétaire, avec son accord, dans le respect des règles de YouTube et de TikTok.</p>";

/* ---------------- Serveur ---------------- */

const json = (v: unknown, status = 200) =>
  new Response(JSON.stringify(v), { status, headers: { "Content-Type": "application/json; charset=utf-8" } });

async function autorise(req: Request) {
  const cle = (req.headers.get("authorization") || "").replace(/^Bearer\s+/i, "").trim();
  if (cle.length < 20) return false;
  const app = await lire<{ empreinte?: string }>("appareil", {});
  return !!app.empreinte && app.empreinte === (await empreinte(cle));
}

Bun.serve({
  port: Number(env.PORT || 3000),
  idleTimeout: 120,
  async fetch(req) {
    const url = new URL(req.url);
    try {
      if (req.method === "GET" && url.pathname === "/") {
        const app = await lire<{ empreinte?: string; depuis?: string }>("appareil", {});
        return json({ nom: "MBAKU", version: "2.0", enLigne: true, telephoneAppaire: !!app.empreinte, stockage: s3 ? "durable" : "mémoire", zaraki: !!env.ZARAKI_TOKEN, version_courses: 1 });
      }

      // Premier lancement de l'appli : le téléphone crée sa propre clé secrète et s'enregistre.
      // Un seul téléphone : les suivants sont refusés (sauf MBAKU_REAPPAIRER=1).
      if (req.method === "POST" && url.pathname === "/appairer") {
        const { cle } = (await req.json().catch(() => ({}))) as { cle?: string };
        if (!cle || cle.length < 20) return json({ error: "Clé invalide." }, 400);
        const app = await lire<{ empreinte?: string }>("appareil", {});
        const e = await empreinte(cle);
        if (app.empreinte === e) return json({ ok: true });
        if (app.empreinte && env.MBAKU_REAPPAIRER !== "1") return json({ error: "Mbaku est déjà lié à un autre téléphone." }, 403);
        await ecrire("appareil", { empreinte: e, depuis: new Date().toISOString() });
        console.log("Nouveau téléphone lié à Mbaku");
        return json({ ok: true });
      }

      if (req.method === "GET" && url.pathname === "/confidentialite") return page("Mbaku · Confidentialité", CONFIDENTIALITE);
      if (req.method === "GET" && url.pathname === "/conditions") return page("Mbaku · Conditions", CONDITIONS);
      // Fichier de vérification du site demandé par TikTok (nom et contenu donnés par TikTok).
      if (req.method === "GET" && env.TIKTOK_VERIF_NOM && url.pathname === "/" + env.TIKTOK_VERIF_NOM) {
        return new Response(env.TIKTOK_VERIF_CONTENU || "", { headers: { "Content-Type": "text/plain" } });
      }

      // État des comptes (pour l'écran de l'appli).
      if (req.method === "GET" && url.pathname === "/comptes") {
        if (!(await autorise(req))) return json({ error: "Téléphone non reconnu." }, 401);
        return json(await etatComptes());
      }

      // « Mbaku, connecte YouTube » : l'appli demande un lien de connexion et l'ouvre.
      if (req.method === "POST" && url.pathname === "/lien") {
        if (!(await autorise(req))) return json({ error: "Téléphone non reconnu." }, 401);
        const { service } = (await req.json().catch(() => ({}))) as { service?: Service };
        if (service !== "youtube" && service !== "tiktok") return json({ error: "Service inconnu." }, 400);
        if (!configure(service)) {
          return json({ error: `La clé d'appli ${nomService(service)} n'est pas encore installée dans mon cerveau. Il faut d'abord la créer sur le site de ${service === "youtube" ? "Google" : "TikTok"}.` }, 409);
        }
        return json({ url: lienConnexion(service) });
      }

      // Retour après « Autoriser » chez Google ou TikTok.
      if (req.method === "GET" && (url.pathname === "/oauth/youtube" || url.pathname === "/oauth/tiktok")) {
        const s = url.pathname.endsWith("youtube") ? "youtube" : "tiktok";
        const state = url.searchParams.get("state") || "";
        const code = url.searchParams.get("code");
        const lien = liens.get(state);
        liens.delete(state);
        if (!code || !lien || lien.service !== s || lien.expire < Date.now()) {
          return page("Mbaku", `<p>Ce lien de connexion a expiré ou a été refusé.<br>Redis « Mbaku, connecte ${nomService(s)} ».</p>`);
        }
        try {
          await echangerCode(s, code);
          console.log(nomService(s) + " connecté à Mbaku");
          return page("Mbaku", `<p style="font-size:20px;color:#fff">${nomService(s)} est connecté ✓</p><p>Tu peux fermer cette page et revenir à Mbaku.</p>`);
        } catch (e: any) {
          console.log("Connexion " + s + " échouée : " + (e?.message || e));
          return page("Mbaku", `<p>La connexion à ${nomService(s)} a échoué : ${String(e?.message || e).replace(/</g, "")}</p>`);
        }
      }

      // Publication d'une vidéo (MP4 accessible par lien) sur YouTube et/ou TikTok.
      if (req.method === "POST" && url.pathname === "/publier") {
        if (!(await autorise(req))) return json({ error: "Téléphone non reconnu." }, 401);
        const b = (await req.json().catch(() => ({}))) as { url?: string; titre?: string; description?: string; plateformes?: Service[] };
        if (!b.url || !b.titre) return json({ error: "Il manque la vidéo ou le titre." }, 400);
        const v = await fetch(b.url);
        if (!v.ok) return json({ error: "Vidéo introuvable." }, 400);
        const video = new Uint8Array(await v.arrayBuffer());
        const resultats: Record<string, string> = {};
        for (const s of b.plateformes || ["youtube", "tiktok"]) {
          try {
            resultats[s] = s === "youtube" ? await publierYoutube(video, b.titre, b.description || b.titre) : await publierTiktok(video, b.titre);
          } catch (e: any) {
            resultats[s] = "échec : " + (e?.message || e);
          }
        }
        return json({ resultats });
      }

      /* ----- Fabrique de vidéos (GitHub Actions) ----- */
      if (req.method === "POST" && url.pathname.startsWith("/video/fabrique/")) {
        if (!(await fabriqueAutorisee(req))) return json({ error: "Fabrique non reconnue." }, 401);
        const etape = url.pathname.split("/").pop();
        if (etape === "script") return json(await preparerScript());
        if (etape === "programmer") {
          const b = (await req.json()) as { url: string; titre: string; description: string; delaiMinutes?: number };
          const p: Programme = { id: crypto.randomUUID(), titre: b.titre, description: b.description, url: b.url, quand: Date.now() + (b.delaiMinutes ?? 60) * 60_000, statut: "en_attente" };
          await ecrire("programme", p);
          const comptes = await etatComptes();
          const ou = (["youtube", "tiktok"] as Service[]).filter((s) => comptes[s].connecte).map(nomService).join(" et ") || "aucun compte connecté pour l'instant";
          await annoncer(`J'ai préparé une nouvelle vidéo : « ${b.titre} ». Je la publie dans ${b.delaiMinutes ?? 60} minutes sur ${ou}. Dis « annule la vidéo » si tu veux l'arrêter.`);
          return json({ ok: true, id: p.id });
        }
        if (etape === "publier") {
          const p = await lire<Programme | null>("programme", null);
          if (!p || p.statut !== "en_attente") return json({ statut: p?.statut || "rien" });
          const v = await fetch(p.url);
          if (!v.ok) return json({ error: "vidéo introuvable" }, 400);
          const video = new Uint8Array(await v.arrayBuffer());
          const comptes = await etatComptes();
          const resultats: Record<string, string> = {};
          for (const s of ["youtube", "tiktok"] as Service[]) {
            if (!comptes[s].connecte) { resultats[s] = "non connecté"; continue; }
            try { resultats[s] = s === "youtube" ? await publierYoutube(video, p.titre, p.description) : await publierTiktok(video, p.titre + "\n" + p.description); }
            catch (e: any) { resultats[s] = "échec : " + (e?.message || e); }
          }
          p.statut = "publiee"; p.resultats = resultats;
          await ecrire("programme", p);
          const ok = Object.entries(resultats).filter(([, r]) => !/échec|non connecté/.test(r)).map(([s]) => nomService(s as Service));
          await annoncer(ok.length ? `Ta vidéo « ${p.titre} » est en ligne sur ${ok.join(" et ")}.` : `Je n'ai pas pu publier la vidéo « ${p.titre} ». Vérifie que YouTube et TikTok sont bien connectés.`);
          return json({ statut: "publiee", resultats });
        }
        return json({ error: "Étape inconnue." }, 404);
      }

      /* ----- Côté téléphone : annonces vocales et annulation ----- */
      if (req.method === "GET" && url.pathname === "/annonces") {
        if (!(await autorise(req))) return json({ error: "Téléphone non reconnu." }, 401);
        const a = await lire<Annonce[]>("annonces", []);
        const nouvelles = a.filter((x) => !x.lue && Date.now() - x.quand < 6 * 3600_000);
        if (nouvelles.length) { a.forEach((x) => (x.lue = true)); await ecrire("annonces", a); }
        return json({ annonces: nouvelles.map((x) => x.texte) });
      }
      if (req.method === "POST" && url.pathname === "/video/annuler") {
        if (!(await autorise(req))) return json({ error: "Téléphone non reconnu." }, 401);
        const p = await lire<Programme | null>("programme", null);
        if (!p || p.statut !== "en_attente") return json({ reponse: "Il n'y a aucune vidéo en attente de publication." });
        p.statut = "annulee";
        await ecrire("programme", p);
        return json({ reponse: `C'est annulé : la vidéo « ${p.titre} » ne sera pas publiée.` });
      }

      if (req.method === "GET" && url.pathname === "/quinte") {
        if (!(await autorise(req))) return json({ error: "Téléphone non reconnu." }, 401);
        const r = Number(url.searchParams.get("r") || 0) || undefined;
        const c = Number(url.searchParams.get("c") || 0) || undefined;
        return json(await pageQuinte(r, c));
      }
      if (req.method === "GET" && url.pathname === "/programme") {
        if (!(await autorise(req))) return json({ error: "Téléphone non reconnu." }, 401);
        try {
          return json(await pageProgramme(url.searchParams.get("date") || undefined));
        } catch (e: any) {
          return json({ erreur: "Je n'arrive pas à avoir le programme des courses : " + (e?.message || e) }, 502);
        }
      }
      if (req.method === "GET" && url.pathname === "/reseaux") {
        if (!(await autorise(req))) return json({ error: "Téléphone non reconnu." }, 401);
        return json(await pageReseaux());
      }

      if (req.method === "POST" && url.pathname === "/ask") {
        if (!(await autorise(req))) return json({ error: "Téléphone non reconnu." }, 401);
        const { message } = (await req.json().catch(() => ({}))) as { message?: string };
        if (!message?.trim()) return json({ error: "Message vide." }, 400);
        return json(await repondre(message));
      }

      return json({ error: "Introuvable." }, 404);
    } catch (e: any) {
      console.log("Erreur : " + (e?.message || e));
      return json({ error: "Mbaku a eu un souci, réessaie." }, 500);
    }
  },
});

console.log("MBAKU en ligne (v2.0) — stockage " + (s3 ? "durable" : "mémoire seulement") + ", Zaraki " + (env.ZARAKI_TOKEN ? "relié" : "non relié"));
