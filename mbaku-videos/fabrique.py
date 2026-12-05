"""
Fabrique de vidéos Mbaku : à partir du script (script.json), crée une vidéo verticale de 15 à 20 secondes
(1080x1920, format TikTok / YouTube Shorts) : voix off, sous-titres animés mot par mot, décor Mbaku.
Aucune image protégée : tout le visuel est dessiné ici.

Usage : python fabrique.py script.json sortie.mp4 [--sans-voix]
"""
import asyncio
import json
import math
import os
import random
import subprocess
import sys
import tempfile
import textwrap

from PIL import Image, ImageDraw, ImageFilter, ImageFont

L, H, IPS = 1080, 1920, 30
OR = (242, 196, 109)
OR_CLAIR = (255, 236, 190)
VIOLET = (124, 92, 255)
BLANC = (255, 255, 255)
VOIX = os.environ.get("MBAKU_VOIX", "fr-FR-HenriNeural")
DOSSIER = os.path.dirname(os.path.abspath(__file__))


def police(taille, gras=True):
    noms = (["Montserrat-ExtraBold.ttf", "Montserrat-Bold.ttf"] if gras else ["Montserrat-Medium.ttf"]) + [
        "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf" if gras else "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf"
    ]
    for n in noms:
        for chemin in (os.path.join(DOSSIER, "polices", n), n):
            if os.path.exists(chemin):
                return ImageFont.truetype(chemin, taille)
    return ImageFont.load_default()


# ---------------- Voix off (Microsoft Edge, gratuite) avec le minutage de chaque mot ----------------

async def _voix(texte, mp3, vitesse=6):
    import edge_tts
    mots = []
    com = edge_tts.Communicate(texte, VOIX, rate=f"+{vitesse}%", boundary="WordBoundary")
    with open(mp3, "wb") as f:
        async for c in com.stream():
            if c["type"] == "audio":
                f.write(c["data"])
            elif c["type"] == "WordBoundary":
                mots.append((c["text"], c["offset"] / 1e7, (c["offset"] + c["duration"]) / 1e7))
    return mots


def duree_audio(chemin):
    r = subprocess.run(["ffprobe", "-v", "error", "-show_entries", "format=duration", "-of", "csv=p=0", chemin],
                       capture_output=True, text=True)
    return float(r.stdout.strip() or 0)


def minutage_regulier(texte, duree):
    mots = texte.split()
    pas = duree / max(1, len(mots))
    return [(m, i * pas, (i + 1) * pas) for i, m in enumerate(mots)]


# ---------------- Décor ----------------

def fond():
    """Ciel de nuit en dégradé + étoiles (image fixe, réutilisée à chaque image)."""
    img = Image.new("RGB", (L, H))
    d = ImageDraw.Draw(img)
    for y in range(H):
        k = y / H
        c = (int(14 - 8 * k), int(9 - 5 * k), int(30 - 22 * k))
        d.line([(0, y), (L, y)], fill=c)
    rnd = random.Random(7)
    for _ in range(170):
        x, y, r = rnd.randrange(L), rnd.randrange(H), rnd.choice([1, 1, 2, 2, 3])
        a = rnd.randrange(90, 230)
        d.ellipse([x - r, y - r, x + r, y + r], fill=(a, a, min(255, a + 20)))
    return img


def halo(taille, couleur, force):
    """Tache lumineuse floue (aurore, halo de l'orbe)."""
    im = Image.new("RGBA", (taille, taille), (0, 0, 0, 0))
    d = ImageDraw.Draw(im)
    for i in range(30, 0, -1):
        r = taille / 2 * i / 30
        a = int(force * (1 - i / 30) ** 1.6 * 255)
        d.ellipse([taille / 2 - r, taille / 2 - r, taille / 2 + r, taille / 2 + r], fill=couleur + (a,))
    return im.filter(ImageFilter.GaussianBlur(taille / 18))


def orbe(rayon):
    """Orbe dorée (centre clair → or → bord violet)."""
    t = rayon * 2
    im = Image.new("RGBA", (t, t), (0, 0, 0, 0))
    d = ImageDraw.Draw(im)
    for i in range(60, 0, -1):
        k = i / 60
        if k > 0.85:
            c = tuple(int(OR[j] + (VIOLET[j] - OR[j]) * (k - 0.85) / 0.15) for j in range(3))
        elif k > 0.35:
            c = tuple(int(OR_CLAIR[j] + (OR[j] - OR_CLAIR[j]) * (k - 0.35) / 0.5) for j in range(3))
        else:
            c = tuple(int(255 + (OR_CLAIR[j] - 255) * k / 0.35) for j in range(3))
        r = rayon * k
        cx, cy = rayon - rayon * 0.12 * (1 - k), rayon - rayon * 0.15 * (1 - k)
        d.ellipse([cx - r, cy - r, cx + r, cy + r], fill=c + (255,))
    return im


# ---------------- Texte ----------------

def lignes_de_mots(mots, fnt, largeur_max):
    """Coupe une phrase (liste de mots) en lignes qui tiennent dans la largeur."""
    lignes, cour = [], []
    for i, m in enumerate(mots):
        essai = " ".join(x for x, _ in cour + [(m, i)])
        if cour and fnt.getlength(essai) > largeur_max:
            lignes.append(cour)
            cour = []
        cour.append((m, i))
    if cour:
        lignes.append(cour)
    return lignes


def ecrire_centre(d, y, texte, fnt, couleur, ombre=True):
    w = fnt.getlength(texte)
    x = (L - w) / 2
    if ombre:
        d.text((x + 4, y + 5), texte, font=fnt, fill=(0, 0, 0, 160))
    d.text((x, y), texte, font=fnt, fill=couleur)


# ---------------- Montage ----------------

def fabriquer(script, sortie, sans_voix=False):
    import re
    def propre(t):
        # Pas d'emoji ni de symbole dans le texte lu et affiché (la police ne les dessine pas).
        return re.sub(r"\s+", " ", re.sub(r"[^\w\s'’.,;:!?«»\-%€$°/()]", "", str(t))).strip()
    accroche = propre(script.get("accroche") or script["titre"])
    phrases = [accroche] + [propre(p) for p in script["phrases"] if propre(p)]
    texte = " ".join(phrases)
    tmp = tempfile.mkdtemp()
    mp3 = os.path.join(tmp, "voix.mp3")

    if sans_voix:
        duree = min(20.0, max(15.0, len(texte.split()) / 3.0))
        subprocess.run(["ffmpeg", "-y", "-loglevel", "error", "-f", "lavfi", "-i", "anullsrc=r=24000:cl=mono", "-t", str(duree), mp3], check=True)
        mots = minutage_regulier(texte, duree - 0.4)
    else:
        mots = asyncio.run(_voix(texte, mp3))
        duree = duree_audio(mp3)
        if duree > 19.5:
            # Trop long pour le format : on accélère un peu la voix (sans dépasser +35 %).
            vitesse = min(35, int(6 + (duree / 19.0 - 1) * 100) + 2)
            mots = asyncio.run(_voix(texte, mp3, vitesse))
            duree = duree_audio(mp3)
        if not mots:
            mots = minutage_regulier(texte, duree - 0.3)
    total = duree + 0.9  # petite respiration à la fin

    # Rattache chaque mot minuté à sa phrase.
    bornes, n = [], 0
    for p in phrases:
        k = len(p.split())
        bornes.append((n, n + k))
        n += k
    mots = mots[:n] if len(mots) >= n else mots + minutage_regulier(" ".join(texte.split()[len(mots):]), 0.5)
    debut_phrase = [mots[a][1] if a < len(mots) else 0 for a, _ in bornes]

    images = illustrations(script, phrases, tmp)
    if not images:
        print("Illustrations IA indisponibles : version dessin animé (emojis, formes et couleurs en mouvement)")
    if os.environ.get("MBAKU_STYLE") != "orbe":
        return rendu_anime(script, phrases, bornes, mots, debut_phrase, images, mp3, total, sortie)

    ciel = fond()
    aurore = halo(1500, VIOLET, 0.55)
    halo_or = halo(760, OR, 0.65)
    boule = orbe(150)
    f_marque = police(40)
    f_accroche = police(92)
    f_texte = police(78)
    f_bas = police(36, gras=False)
    texte_brut = [p.split() for p in phrases]

    rnd = random.Random(3)
    particules = [(rnd.uniform(1.3, 2.6), rnd.uniform(0, 6.28), rnd.uniform(-0.6, 0.6), rnd.uniform(3, 7)) for _ in range(46)]

    images = int(total * IPS)
    proc = subprocess.Popen(
        ["ffmpeg", "-y", "-loglevel", "error", "-f", "rawvideo", "-pix_fmt", "rgb24", "-s", f"{L}x{H}", "-r", str(IPS), "-i", "-",
         "-i", mp3, "-filter_complex", "[1:a]apad,atrim=0:" + f"{total:.2f}" + "[a]", "-map", "0:v", "-map", "[a]",
         "-c:v", "libx264", "-preset", "medium", "-crf", "20", "-pix_fmt", "yuv420p", "-c:a", "aac", "-b:a", "160k",
         "-movflags", "+faststart", "-shortest", sortie],
        stdin=subprocess.PIPE)

    for i in range(images):
        t = i / IPS
        im = ciel.copy().convert("RGBA")
        # Aurore qui ondule.
        ax = int(L / 2 - 750 + 120 * math.sin(t * 0.6))
        ay = int(H * 0.30 - 750 + 80 * math.cos(t * 0.45))
        im.alpha_composite(aurore, (ax, ay))

        # Orbe qui respire au rythme de la voix (plus grosse quand un mot est prononcé).
        parle = any(a <= t <= b for _, a, b in mots)
        pouls = 1 + 0.05 * math.sin(t * 6) + (0.06 if parle else 0)
        cx, cy = L // 2, int(H * 0.27)
        h2 = halo_or.resize((int(760 * pouls), int(760 * pouls)))
        im.alpha_composite(h2, (cx - h2.width // 2, cy - h2.height // 2))
        d = ImageDraw.Draw(im, "RGBA")  # RGBA : les couleurs transparentes se mélangent au décor
        # Anneaux inclinés.
        for k in range(3):
            rr = int(150 * pouls * (1.45 + 0.22 * k))
            inc = 0.25 + 0.17 * k
            ang = t * (0.5 + 0.2 * k) + k * 2.1
            pts = []
            for s in range(0, 361, 6):
                a = math.radians(s)
                x0, y0 = rr * math.cos(a), rr * inc * math.sin(a)
                pts.append((cx + x0 * math.cos(ang) - y0 * math.sin(ang), cy + x0 * math.sin(ang) + y0 * math.cos(ang)))
            d.line(pts, fill=(VIOLET if k == 1 else OR) + (150,), width=4 - k)
        b = boule.resize((int(300 * pouls), int(300 * pouls)))
        im.alpha_composite(b, (cx - b.width // 2, cy - b.height // 2))
        for rp, a0, v, tl in particules:
            a = a0 + t * v * 2
            x, y = cx + math.cos(a) * 150 * rp, cy + math.sin(a) * 150 * rp * 0.45
            d.ellipse([x - tl / 2, y - tl / 2, x + tl / 2, y + tl / 2], fill=OR_CLAIR + (200 if math.sin(a) > 0 else 90,))

        # Marque en haut.
        ecrire_centre(d, 120, "M B A K U", f_marque, OR, ombre=False)

        # Phrase en cours, mot par mot (le mot prononcé est en or).
        idx = max([j for j, dp in enumerate(debut_phrase) if dp <= t + 0.05] or [0])
        a_mot, b_mot = bornes[idx]
        fnt = f_accroche if idx == 0 else f_texte
        lignes = lignes_de_mots(texte_brut[idx], fnt, L - 140)
        hauteur_ligne = int(fnt.size * 1.22)
        y = int(H * 0.56) - (len(lignes) * hauteur_ligne) // 2
        # Apparition : la phrase monte légèrement.
        age = t - debut_phrase[idx]
        y += int(max(0, 40 * (1 - age / 0.25)))
        for ligne in lignes:
            largeur = fnt.getlength(" ".join(m for m, _ in ligne))
            x = (L - largeur) / 2
            for m, j in ligne:
                g = a_mot + j
                actif = g < len(mots) and mots[g][1] <= t
                courant = g < len(mots) and mots[g][1] <= t <= mots[g][2] + 0.08
                couleur = OR if courant else (BLANC if actif or idx == 0 else (205, 198, 230))
                d.text((x + 4, y + 6), m, font=fnt, fill=(0, 0, 0, 170))
                d.text((x, y), m, font=fnt, fill=couleur)
                x += fnt.getlength(m + " ")
            y += hauteur_ligne

        # Barre de progression dorée + invitation.
        d.rounded_rectangle([90, H - 210, L - 90, H - 200], radius=5, fill=(58, 50, 86))
        d.rounded_rectangle([90, H - 210, 90 + int((L - 180) * min(1, t / total)), H - 200], radius=5, fill=OR)
        ecrire_centre(d, H - 170, "Abonne-toi pour l'actu en 20 secondes", f_bas, (220, 212, 245), ombre=False)

        proc.stdin.write(im.convert("RGB").tobytes())

    proc.stdin.close()
    if proc.wait() != 0:
        raise SystemExit("ffmpeg a échoué")
    print(f"Vidéo prête : {sortie} ({total:.1f} s)")


# ---------------- Version animée : illustrations générées + mouvement ----------------

STYLE = ("vibrant cinematic digital illustration, dynamic composition, dramatic lighting, rich colors, "
         "highly detailed, vertical format, no text, no letters, no watermark, no logo")


def illustrations(script, phrases, dossier):
    """Une illustration originale par phrase, générée par IA (Pollinations, gratuit, sans clé). None si indisponible."""
    if os.environ.get("MBAKU_SANS_IMAGES"):
        return None
    import urllib.parse
    import urllib.request
    sujet = script.get("sujet") or script.get("titre", "")
    invites = script.get("images") or [f"{sujet}. {p}" for p in phrases]
    chemins = []
    for i, invite in enumerate(invites[: len(phrases)]):
        url = ("https://image.pollinations.ai/prompt/" + urllib.parse.quote(f"{invite}. {STYLE}")
               + f"?width=1080&height=1920&nologo=true&model=flux&seed={random.randint(1, 10**6)}")
        chemin = os.path.join(dossier, f"image{i}.jpg")
        ok = False
        for essai in range(1):
            try:
                req = urllib.request.Request(url, headers={"User-Agent": "Mbaku/1.0"})
                with urllib.request.urlopen(req, timeout=40) as r, open(chemin, "wb") as f:
                    f.write(r.read())
                im = Image.open(chemin).convert("RGB")
                if im.width < 300:
                    raise ValueError("image trop petite")
                ok = True
                break
            except Exception as e:
                print(f"Image {i + 1}, essai {essai + 1} : {e}")
        if not ok:
            return None
        chemins.append(chemin)
    # Recadrage au format vertical 1080x1920, avec une marge pour pouvoir zoomer et glisser.
    images = []
    for c in chemins:
        im = Image.open(c).convert("RGB")
        k = max(L * 1.25 / im.width, H * 1.25 / im.height)
        im = im.resize((int(im.width * k), int(im.height * k)), Image.LANCZOS)
        images.append(im)
    return images


def adoucir(x):
    return 0.5 - 0.5 * math.cos(math.pi * max(0.0, min(1.0, x)))


def rebond(x):
    """0 → 1 avec un léger dépassement (effet « pop »)."""
    x = max(0.0, min(1.0, x))
    return 1 + 2.2 * (x - 1) ** 3 + 1.2 * (x - 1) ** 2 if x < 1 else 1.0


def cadre(im, t, duree_scene, sens):
    """Mouvement de caméra (zoom + glissé) sur une illustration : effet « vivant »."""
    p = adoucir(t / max(0.1, duree_scene))
    zoom = 1.0 + 0.16 * p if sens % 2 == 0 else 1.16 - 0.14 * p
    w, h = int(L * 1.25 / zoom), int(H * 1.25 / zoom)
    dx = [0.2, 0.8, 0.5, 0.3, 0.7][sens % 5]
    dy = [0.3, 0.6, 0.2, 0.7, 0.4][sens % 5]
    x = int((im.width - w) * (dx + (0.5 - dx) * p))
    y = int((im.height - h) * (dy + (0.5 - dy) * p))
    return im.crop((x, y, x + w, y + h)).resize((L, H), Image.BILINEAR)


def degrade_bas():
    """Voile sombre en bas et en haut pour que le texte reste lisible sur n'importe quelle image."""
    v = Image.new("RGBA", (L, H), (0, 0, 0, 0))
    d = ImageDraw.Draw(v)
    for y in range(H):
        a = 0
        if y > H * 0.45:
            a = int(215 * ((y - H * 0.45) / (H * 0.55)) ** 1.3)
        elif y < 260:
            a = int(140 * (1 - y / 260))
        d.line([(0, y), (L, y)], fill=(6, 4, 14, a))
    return v


# ---------------- Mode « dessin animé » (sans images IA) ----------------

EMOJI_POLICE = "/usr/share/fonts/truetype/noto/NotoColorEmoji.ttf"
MOTS_EMOJI = [
    ("robot", "🤖"), ("humano", "🤖"), ("chat", "🐱"), ("félin", "🐱"), ("chien", "🐶"), ("oiseau", "🐦"), ("poisson", "🐟"),
    ("requin", "🦈"), ("baleine", "🐋"), ("dauphin", "🐬"), ("singe", "🐒"), ("lion", "🦁"), ("ours", "🐻"), ("insecte", "🐞"),
    ("abeille", "🐝"), ("dinosaure", "🦖"), ("fossile", "🦴"), ("espace", "🚀"), ("fusée", "🚀"), ("lune", "🌕"), ("mars", "🪐"),
    ("planète", "🪐"), ("étoile", "⭐"), ("soleil", "☀️"), ("satellite", "🛰️"), ("astronaute", "👨‍🚀"), ("record", "🏆"),
    ("guinness", "🏆"), ("champion", "🏆"), ("victoire", "🥇"), ("médaille", "🥇"), ("foot", "⚽"), ("match", "⚽"), ("but", "⚽"),
    ("basket", "🏀"), ("tennis", "🎾"), ("course", "🏃"), ("vélo", "🚴"), ("voiture", "🚗"), ("avion", "✈️"), ("train", "🚄"),
    ("bateau", "🚢"), ("argent", "💰"), ("euro", "💶"), ("dollar", "💵"), ("prix", "🏷️"), ("ia", "🧠"), ("intelligence", "🧠"),
    ("cerveau", "🧠"), ("ordinateur", "💻"), ("téléphone", "📱"), ("internet", "🌐"), ("jeu", "🎮"), ("musique", "🎵"), ("danse", "💃"),
    ("dansé", "💃"), ("film", "🎬"), ("cinéma", "🎬"), ("livre", "📚"), ("école", "🏫"), ("cuisine", "🍳"), ("pizza", "🍕"),
    ("chocolat", "🍫"), ("café", "☕"), ("océan", "🌊"), ("mer", "🌊"), ("pluie", "🌧️"), ("neige", "❄️"), ("froid", "🥶"),
    ("chaud", "🔥"), ("feu", "🔥"), ("volcan", "🌋"), ("arbre", "🌳"), ("forêt", "🌲"), ("fleur", "🌸"), ("terre", "🌍"),
    ("monde", "🌍"), ("ville", "🏙️"), ("chine", "🇨🇳"), ("japon", "🇯🇵"), ("france", "🇫🇷"), ("paris", "🗼"), ("usa", "🇺🇸"),
    ("américain", "🇺🇸"), ("chercheur", "🔬"), ("scientifique", "🔬"), ("science", "🔬"), ("découverte", "🔍"), ("médecin", "🩺"),
    ("seconde", "⏱️"), ("miroir", "🪞"), ("lumi", "💡"), ("laser", "🔦"), ("physicien", "⚛️"), ("eau", "💧"), ("santé", "💪"), ("vitesse", "⚡"), ("rapide", "⚡"), ("électrique", "🔋"), ("énergie", "⚡"), ("bébé", "👶"), ("fête", "🎉"),
    ("anniversaire", "🎂"), ("idée", "💡"), ("question", "🤔"), ("imaginez", "🤩"), ("incroyable", "🤯"), ("drôle", "😂"),
    ("rire", "😂"), ("amour", "❤️"), ("cœur", "❤️"), ("sommeil", "😴"), ("mange", "😋"),
]
PALETTES = [((255, 94, 98), (255, 195, 113)), ((86, 204, 242), (47, 128, 237)), ((168, 85, 247), (236, 72, 153)),
            ((52, 211, 153), (16, 185, 129)), ((251, 191, 36), (245, 101, 101)), ((99, 102, 241), (14, 165, 233))]


def emoji_de(phrase, defaut, eviter=None):
    t = phrase.lower()
    trouves = [e for mot, e in MOTS_EMOJI if mot in t]
    for e in trouves:
        if e != eviter:
            return e
    return trouves[0] if trouves else defaut


_cache_emoji = {}


def image_emoji(e, taille):
    cle = (e, taille)
    if cle not in _cache_emoji:
        try:
            f = ImageFont.truetype(EMOJI_POLICE, 109)
            im = Image.new("RGBA", (180, 160), (0, 0, 0, 0))
            ImageDraw.Draw(im).text((10, 10), e, font=f, embedded_color=True)
            im = im.crop(im.getbbox() or (0, 0, 1, 1))
            k = taille / max(im.width, im.height)
            _cache_emoji[cle] = im.resize((max(1, int(im.width * k)), max(1, int(im.height * k))), Image.LANCZOS)
        except Exception:
            _cache_emoji[cle] = None
    return _cache_emoji[cle]


def scene_dessin(t, idx, age, emojis, palettes, taches):
    """Fond coloré qui ondule, taches de couleur en mouvement, gros emoji qui rebondit et confettis."""
    c1, c2 = palettes[idx % len(palettes)]
    fond_img = Image.new("RGB", (L // 8, H // 8))
    px = fond_img.load()
    ox = math.sin(t * 0.7) * 0.3
    for y in range(H // 8):
        for x in range(0, L // 8):
            k = max(0.0, min(1.0, (y / (H / 8)) * 0.85 + (x / (L / 8)) * 0.25 * math.sin(t * 0.5 + ox)))
            px[x, y] = tuple(int(c1[j] * (1 - k) + c2[j] * k * 0.55) for j in range(3))
    im = fond_img.resize((L, H), Image.BILINEAR).convert("RGBA")
    # Taches lumineuses qui se promènent.
    for j, (tache, vx, vy, ph) in enumerate(taches):
        x = int(L / 2 + math.sin(t * vx + ph) * L * 0.45 - tache.width / 2)
        y = int(H * 0.35 + math.cos(t * vy + ph) * H * 0.3 - tache.height / 2)
        im.alpha_composite(tache, (x, y))
    # Confettis / petits emojis qui flottent.
    d = ImageDraw.Draw(im)
    rnd = random.Random(idx * 97)
    for k in range(26):
        x0, v, ph, tl = rnd.uniform(0, L), rnd.uniform(60, 160), rnd.uniform(0, 6.28), rnd.uniform(10, 22)
        y = (rnd.uniform(0, H) - t * v) % H
        x = x0 + 30 * math.sin(t * 1.3 + ph)
        coul = (255, 255, 255) if k % 3 else OR_CLAIR
        if k % 2:
            d.ellipse([x - tl / 2, y - tl / 2, x + tl / 2, y + tl / 2], fill=coul)
        else:
            a = t * 3 + ph
            pts = [(x + tl * math.cos(a + q * 2.094), y + tl * math.sin(a + q * 2.094)) for q in range(3)]
            d.polygon(pts, fill=coul)
    # Le gros emoji de la scène : arrive en rebondissant, puis se dandine.
    e = image_emoji(emojis[idx], 460)
    if e is not None:
        k = rebond(age / 0.45)
        bob = math.sin(t * 4.2) * 22
        ecrase = 1 + 0.06 * math.sin(t * 8.4)
        w, h = max(1, int(e.width * k * ecrase)), max(1, int(e.height * k / ecrase))
        e2 = e.resize((w, h), Image.BILINEAR).rotate(math.sin(t * 2.6) * 9, resample=Image.BICUBIC, expand=True)
        cx, cy = L // 2, int(H * 0.33 + bob)
        # Ombre au sol.
        ombre = Image.new("RGBA", (360, 70), (0, 0, 0, 0))
        ImageDraw.Draw(ombre).ellipse([0, 0, 359, 69], fill=(0, 0, 0, 70))
        sw = max(1, int(360 * (0.8 - bob / 200)))
        ombre = ombre.resize((sw, 50))
        im.alpha_composite(ombre, (cx - sw // 2, int(H * 0.33) + 250))
        im.alpha_composite(e2, (cx - e2.width // 2, cy - e2.height // 2))
    return im.convert("RGB")


def rendu_anime(script, phrases, bornes, mots, debut_phrase, images, mp3, total, sortie):
    voile = degrade_bas()
    badge = orbe(34)
    lueur = halo(160, OR, 0.7)
    f_marque = police(34)
    f_accroche = police(96)
    f_texte = police(80)
    f_bas = police(34, gras=False)
    rnd = random.Random(11)
    poussieres = [(rnd.uniform(0, L), rnd.uniform(0, H), rnd.uniform(14, 40), rnd.uniform(2, 5), rnd.uniform(0, 6.28)) for _ in range(40)]
    texte_brut = [p.split() for p in phrases]
    fins = debut_phrase[1:] + [total]
    defaut = script.get("emoji") or "✨"
    emojis = [script.get("emoji") or emoji_de(phrases[0], defaut)]
    proposes = [e for e in (script.get("emojis") or []) if isinstance(e, str) and e.strip()]
    for j, p in enumerate(phrases[1:]):
        emojis.append(proposes[j].strip() if j < len(proposes) else emoji_de(p, "✨", eviter=emojis[-1]))
    palettes = PALETTES[random.randrange(len(PALETTES)):] + PALETTES
    taches = [(halo(700, c, 0.35), rnd.uniform(0.2, 0.5), rnd.uniform(0.2, 0.45), rnd.uniform(0, 6.28))
              for c in [(255, 255, 255), OR, VIOLET]]

    def vue(j, a):
        if images:
            return cadre(images[j], a, (fins[j] - (0.0 if j == 0 else debut_phrase[j])) + 0.4, j)
        return scene_dessin(t, j, a, emojis, palettes, taches)

    proc = subprocess.Popen(
        ["ffmpeg", "-y", "-loglevel", "error", "-f", "rawvideo", "-pix_fmt", "rgb24", "-s", f"{L}x{H}", "-r", str(IPS), "-i", "-",
         "-i", mp3, "-filter_complex", "[1:a]apad,atrim=0:" + f"{total:.2f}" + "[a]", "-map", "0:v", "-map", "[a]",
         "-c:v", "libx264", "-preset", "medium", "-crf", "20", "-pix_fmt", "yuv420p", "-c:a", "aac", "-b:a", "160k",
         "-movflags", "+faststart", "-shortest", sortie],
        stdin=subprocess.PIPE)

    for i in range(int(total * IPS)):
        t = i / IPS
        idx = max([j for j, dp in enumerate(debut_phrase) if dp <= t + 0.05] or [0])
        debut, fin = (0.0 if idx == 0 else debut_phrase[idx]), fins[idx]
        age = t - debut

        # Image de la scène, avec mouvement de caméra ; fondu enchaîné sur la scène précédente.
        img = vue(idx, age)
        if idx > 0 and age < 0.3:
            prec = vue(idx - 1, t - (0.0 if idx == 1 else debut_phrase[idx - 1]))
            img = Image.blend(prec, img, adoucir(age / 0.3))
        im = img.convert("RGBA")
        im.alpha_composite(voile)
        d = ImageDraw.Draw(im)

        # Poussières lumineuses qui montent doucement.
        for x0, y0, v, r, ph in poussieres:
            y = (y0 - t * v * 6) % H
            x = x0 + 18 * math.sin(t * 0.8 + ph)
            a = int(110 + 90 * math.sin(t * 2 + ph))
            d.ellipse([x - r, y - r, x + r, y + r], fill=(255, 230, 180, max(30, a)))

        # Badge Mbaku (petite orbe qui pulse) en haut.
        pouls = 1 + 0.08 * math.sin(t * 5)
        g = lueur.resize((int(160 * pouls),) * 2)
        im.alpha_composite(g, (L // 2 - 150 - g.width // 2, 128 - g.height // 2))
        im.alpha_composite(badge, (L // 2 - 150 - 34, 128 - 34))
        d.text((L // 2 - 95, 108), "M B A K U", font=f_marque, fill=OR)

        # Sous-titres « pop » : chaque mot apparaît en rebondissant au moment où il est dit.
        a_mot, _ = bornes[idx]
        fnt = f_accroche if idx == 0 else f_texte
        lignes = lignes_de_mots(texte_brut[idx], fnt, L - 130)
        hl = int(fnt.size * 1.2)
        y = int(H * 0.62) - (len(lignes) * hl) // 2
        if idx == 0:  # l'accroche arrive avec un zoom
            y += int(60 * (1 - rebond(age / 0.4)))
        # Panneau sombre translucide derrière les sous-titres (lisible sur n'importe quelle image).
        panneau = Image.new("RGBA", (L - 60, len(lignes) * hl + 60), (0, 0, 0, 0))
        ImageDraw.Draw(panneau).rounded_rectangle([0, 0, panneau.width - 1, panneau.height - 1], radius=40, fill=(10, 6, 22, 120))
        im.alpha_composite(panneau, (30, y - 28))
        for ligne in lignes:
            largeur = fnt.getlength(" ".join(m for m, _ in ligne))
            x = (L - largeur) / 2
            for m, j in ligne:
                gidx = a_mot + j
                t_mot = mots[gidx][1] if gidx < len(mots) else debut
                fin_mot = mots[gidx][2] if gidx < len(mots) else fin
                apparu = t >= t_mot - 0.04 or idx == 0
                lw = fnt.getlength(m)
                if apparu:
                    k = 1.0 if idx == 0 else rebond((t - t_mot + 0.04) / 0.22)
                    suivant = mots[gidx + 1][1] if gidx + 1 < len(mots) else fin
                    courant = t_mot <= t < max(suivant, fin_mot)
                    if courant and idx > 0:
                        d.rounded_rectangle([x - 12, y - 4, x + lw + 12, y + fnt.size + 14], radius=18, fill=OR)
                        couleur = (20, 12, 30)
                    else:
                        couleur = OR_CLAIR if idx == 0 else BLANC
                    dy = int((1 - k) * 40)
                    if not (courant and idx > 0):
                        d.text((x + 4, y + 5 + dy), m, font=fnt, fill=(0, 0, 0))
                    d.text((x, y + dy), m, font=fnt, fill=couleur)
                x += lw + fnt.getlength(" ")
            y += hl

        # Barre de progression + invitation.
        d.rounded_rectangle([90, H - 200, L - 90, H - 190], radius=5, fill=(70, 60, 95))
        d.rounded_rectangle([90, H - 200, 90 + int((L - 180) * min(1, t / total)), H - 190], radius=5, fill=OR)
        ecrire_centre(d, H - 165, "Abonne-toi pour l'actu en 20 secondes", f_bas, (230, 222, 250), ombre=False)

        proc.stdin.write(im.convert("RGB").tobytes())

    proc.stdin.close()
    if proc.wait() != 0:
        raise SystemExit("ffmpeg a échoué")
    print(f"Vidéo animée prête : {sortie} ({total:.1f} s)")


if __name__ == "__main__":
    s = json.load(open(sys.argv[1], encoding="utf-8"))
    fabriquer(s, sys.argv[2], sans_voix="--sans-voix" in sys.argv)
