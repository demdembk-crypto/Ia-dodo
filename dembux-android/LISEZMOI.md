# Dembux pour Android

App vocale pour parler à Dembux (serveur quinte-flux sur Railway).

- Gros bouton micro : tu parles, Dembux répond à voix haute.
- Tu peux aussi écrire.
- Bouton « Dembux » dans les réglages rapides (volet du haut) : lance l'écoute directement, même écran verrouillé.
- Le code d'accès se tape dans l'app au premier lancement : aucun code ni clé n'est dans ce dépôt.

L'APK est compilé automatiquement par GitHub (onglet Actions) à chaque modification,
et publié dans les Releases du dépôt (fichier `Dembux.apk`).

À venir : mot d'éveil « Turfiste » (nécessite une clé Picovoice).

Signature : une seule clé, créée une fois sur GitHub, pour que les mises à jour s'installent par-dessus.

- 3.4.0 : actions passées par Zaraki (contrôlées par Sentinel) et notifications de Zaraki (rappels, tâches programmées, alertes).
- 3.5.0 : Sentinel complet. Les messages douteux sont vérifiés par Zaraki, toutes les alertes du téléphone vont dans le journal de Zaraki, le rapport vocal inclut Zaraki.
