// MBAKU - cerveau en ligne (v1.0)
// Assistant personnel 100 % vocal, à part de Zaraki : concentration, conseils, recherches Internet.
// Les messages (SMS, WhatsApp) sont gérés sur le téléphone : rien ne passe ici.
// Routes : GET / (santé)  POST /appairer {cle}  POST /ask {message} (Authorization: Bearer <cle>)
// Variables : GROQ_API_KEY, GEMINI_API_KEY, S3_* (références vers le service zaraki),
//   MBAKU_REAPPAIRER=1 pour autoriser un nouveau téléphone, MODELE, MODELE_RECHERCHE, GEMINI_MODEL
import { S3Client } from "bun";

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
    "tes réponses sont lues à voix haute, donc courtes (deux à quatre phrases), naturelles, sans listes, sans symboles, sans emojis, sans liens. " +
    "Tu réponds toujours en français et tu le tutoies. Tes missions : l'aider à se concentrer et à s'organiser, " +
    "lui donner de bons conseils concrets et honnêtes, trouver ce qu'il veut sur Internet. " +
    "Tu es chaleureux, motivant et franc : si tu ne sais pas, tu le dis. " +
    "Nous sommes le " + maintenant() + " (heure de Paris). " +
    (souvenirs.length ? "Ce que tu sais de lui : " + souvenirs.slice(-30).join(" ; ") + ". " : "") +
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

async function rechercher(requete: string, question: string): Promise<string> {
  const consigne =
    "Tu es MBAKU. Cherche sur Internet puis réponds en français, en deux à quatre phrases courtes faites pour être lues à voix haute, " +
    "sans liens, sans listes ni symboles. Donne les faits vérifiés les plus récents et précise la date si c'est utile. " +
    "Nous sommes le " + maintenant() + " (heure de Paris).";
  const messages = [
    { role: "system", content: consigne },
    { role: "user", content: "Question : " + question + "\nÀ chercher : " + requete },
  ];
  for (const modele of [env.MODELE_RECHERCHE || "groq/compound", "groq/compound-mini"]) {
    try {
      return await appeler(GROQ_URL, env.GROQ_API_KEY, { model: modele, messages, temperature: 0.4 }, 45_000);
    } catch (e: any) {
      console.log("Recherche " + modele + " indisponible : " + (e?.message || e));
    }
  }
  // Dernier recours : Gemini avec la recherche Google intégrée.
  try {
    return await appeler(GEMINI_URL, env.GEMINI_API_KEY, {
      model: env.GEMINI_MODEL || "gemini-3.5-flash",
      messages,
      tools: [{ google_search: {} }],
    }, 45_000);
  } catch (e: any) {
    console.log("Recherche Gemini indisponible : " + (e?.message || e));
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

async function repondre(question: string): Promise<{ reponse: string; recherche: boolean }> {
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

  const messages = [{ role: "system", content: personnalite() }, ...historique.slice(-12), { role: "user", content: q }];
  let brut = await discuter(messages);
  let recherche = false;
  const r = brut.match(/RECHERCHE\s*:\s*(.+)/i);
  if (r) {
    recherche = true;
    brut = await rechercher(r[1].trim(), q);
  }
  const reponse = nettoyer(brut) || "Je n'ai pas de réponse pour l'instant.";
  historique.push({ role: "user", content: q }, { role: "assistant", content: reponse });
  historique = historique.slice(-40);
  await ecrire("historique", historique);
  return { reponse, recherche };
}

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
        return json({ nom: "MBAKU", version: "1.0", enLigne: true, telephoneAppaire: !!app.empreinte, stockage: s3 ? "durable" : "mémoire" });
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

console.log("MBAKU en ligne (v1.0) — stockage " + (s3 ? "durable" : "mémoire seulement"));
