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
    accroche = script.get("accroche") or script["titre"]
    phrases = [accroche] + list(script["phrases"])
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


if __name__ == "__main__":
    s = json.load(open(sys.argv[1], encoding="utf-8"))
    fabriquer(s, sys.argv[2], sans_voix="--sans-voix" in sys.argv)
