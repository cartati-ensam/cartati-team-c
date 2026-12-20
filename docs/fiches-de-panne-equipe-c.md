# Fiches de panne — Équipe C (CFL-104)

Pour chaque panne : ce que fait l'émetteur (`issuer-service`), et où le voir dans les logs et dans Zipkin.
Les 4 premières sont celles du mode panne de l'enseignant (`switch-service.provides-to.teacher.yaml`, CFL-100).
La 5ᵉ est propre à l'équipe C : `card-service` arrêté.

| Fiche | L'émetteur reçoit | L'émetteur fait | Argent réservé à la fin |
|---|---|---|---|
| [1. BANQUE_LENTE](#fiche-1--banque_lente) | seulement l'annulation | la mémorise | 0 |
| [2. BANQUE_INDISPONIBLE](#fiche-2--banque_indisponible) | rien | rien | 0 |
| [3. REPONSE_PERDUE](#fiche-3--reponse_perdue) | l'autorisation, puis l'annulation | réserve, puis libère | 0 |
| [4. MESSAGE_DUPLIQUE](#fiche-4--message_duplique) | deux fois la même autorisation | réserve une fois, renvoie la même réponse | une seule fois le montant |
| [5. card-service arrêté](#fiche-5--card-service-arrêté) | l'autorisation | refuse : carte non vérifiable | 0 |

**La règle commune :** dans le doute, l'émetteur n'accepte jamais, et un paiement annulé ou en double ne
bloque jamais d'argent en trop.

> **D'où viennent les captures.** Vrais logs et vraies traces du 2026-12-20, sur une machine locale : vrais
> `switch-service`, `fraud-service`, `issuer-service` et `card-service`, PostgreSQL, RabbitMQ et Zipkin. Les
> paiements (42,00 MAD, canal `TERMINAL`) ont été envoyés directement au switch, sans la gateway ni
> `acquirer-service`. À refaire sur l'environnement commun avec la procédure ci-dessous.

## Rejouer une panne

```bash
# 1. Activer la panne (token d'un ENSEIGNANT ; un ADMIN est refusé)
curl -X PUT http://localhost:8080/api/admin/fault-mode/REPONSE_PERDUE \
  -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' -d '{"enabled":true}'

# 2. Faire un paiement, noter son transactionId
TX=<transactionId>

# 3. Les logs de l'émetteur pour ce paiement (depuis cartati-platform/deploy)
docker compose --env-file .env logs issuer-service | grep "$TX"

# 4. Ce que l'émetteur a enregistré
docker compose --env-file .env exec postgres psql -U postgres -d issuer_db \
  -c "SELECT status, refusal_code, amount_cents FROM authorizations WHERE transaction_id = '$TX'" \
  -c "SELECT entry_type, amount_cents FROM ledger_entries WHERE transaction_id = '$TX'"

# 5. Tout désactiver
curl -X DELETE http://localhost:8080/api/admin/fault-mode -H "Authorization: Bearer $TOKEN"
```

**Zipkin** (<http://localhost:9411>) : **+** → `tagQuery` → `transactionId=<transactionId>` → **Run Query**.

### À savoir avant une démonstration

- **Un paiement donne plusieurs traces, pas une seule.** Le switch appelle l'émetteur avec un client HTTP qui ne
  transmet pas l'identifiant de trace (`IssuerClient`, `RestClient.builder()` ; règle 3 de « Tracing » dans
  `conventions.md`). Il faut donc chercher par `transactionId`, pas par `traceId`.
- **L'émetteur n'écrit jamais `fault=...`** : il ne sait pas qu'une panne est simulée. Ce marqueur est dans les
  logs du switch.
- **Le disjoncteur du switch.** Dès que la moitié des derniers appels à l'émetteur a échoué (sur 5 appels au
  moins), le switch n'appelle plus l'émetteur pendant 30 s : tout paiement est refusé `BANQUE_INDISPONIBLE`,
  même sans panne active et sans rien dans les logs de l'émetteur. Attendre 30 s, ou intercaler des paiements
  normaux.
- **L'anti-fraude.** La même carte est refusée `SUSPICION_FRAUDE` à partir du 6ᵉ paiement en 10 minutes. Prévoir
  plusieurs cartes.
- **Le premier paiement après un démarrage** peut être refusé : `fraud-service` n'a pas répondu en 300 ms. Faire
  un paiement de chauffe.

Dans les extraits ci-dessous, la date, le `traceId`, `txn=<transactionId>` et l'`eventId` sont retirés de chaque
ligne pour la lisibilité. Pour le switch, seules les lignes `WARN` sont gardées.

---

## Fiche 1 — BANQUE_LENTE

| | |
|---|---|
| **Panne** | Le switch attend `delayMs` (4000 ms par défaut) **avant** d'appeler l'émetteur |
| **Ce qui se passe** | À 3 s, le switch abandonne son appel et envoie une annulation |
| **Ce que reçoit l'émetteur** | **Seulement l'annulation.** L'autorisation n'est jamais partie |
| **Ce que fait l'émetteur** | Il ne connaît pas ce paiement. Il enregistre quand même une ligne `ANNULEE` sans montant et répond `ANNULEE` |
| **Pourquoi** | Si l'autorisation arrivait en retard, il la refuserait au lieu de réserver l'argent d'un paiement déjà abandonné |
| **Résultat** | `REFUSEE` / `BANQUE_INDISPONIBLE` en 3457 ms. Rien réservé, aucune ligne dans `ledger_entries` |

**Logs** (`aeb2e56d-d220-4000-a5a4-675a8e33d8c5`)

```text
switch   16:53:47.534 WARN FaultModeService : fault=BANQUE_LENTE applied to issuer authorization
switch   16:53:50.539 WARN SwitchAuthorizationService : issuer-service authorization timed out; sending reversal
issuer   16:53:50.704 INFO ReversalService : Annulation reçue avant l'autorisation : mémorisée
```

À montrer : les 3 secondes entre les deux lignes du switch, et **aucune** ligne « Montant réservé » chez
l'émetteur.

**Zipkin** : le switch dure 3,4 s. L'émetteur n'a qu'un appel, `/reversal`, très court : la lenteur n'est pas
chez lui.

![Les traces du paiement](captures/CFL-104/BANQUE_LENTE-zipkin-liste.png)
![Le switch : 3,4 s, avec le span switch.fault](captures/CFL-104/BANQUE_LENTE-zipkin-switch.png)
![L'émetteur : l'annulation seule](captures/CFL-104/BANQUE_LENTE-zipkin-annulation.png)

Avec `delayMs` nettement sous 3000, l'appel finit par partir et le paiement est traité normalement.

---

## Fiche 2 — BANQUE_INDISPONIBLE

| | |
|---|---|
| **Panne** | Le switch n'appelle pas l'émetteur |
| **Ce que reçoit l'émetteur** | Rien, pas même une annulation |
| **Ce que fait l'émetteur** | Rien. Aucune ligne dans `authorizations` ni dans `ledger_entries` |
| **Pourquoi pas d'annulation** | Rien n'a été envoyé : il n'y a rien à annuler |
| **Résultat** | `REFUSEE` / `BANQUE_INDISPONIBLE` en 215 ms. Rien réservé |

**Logs** (`df45ca6b-46a2-49de-8c26-8e6ac823256e`)

```text
switch   16:53:58.523 WARN FaultModeService : fault=BANQUE_INDISPONIBLE applied to issuer authorization
switch   16:53:58.525 WARN SwitchAuthorizationService : issuer-service unavailable; refusing transaction
issuer   (aucune ligne pour ce transactionId)
```

À montrer : le `grep` du `transactionId` dans les logs de l'émetteur ne renvoie rien.

**Zipkin** : une seule trace, celle du switch. Aucun `issuer-service`.

![Une seule trace, sans issuer-service](captures/CFL-104/BANQUE_INDISPONIBLE-zipkin-liste.png)

---

## Fiche 3 — REPONSE_PERDUE

| | |
|---|---|
| **Panne** | Le switch appelle l'émetteur, puis jette sa réponse |
| **Ce que reçoit l'émetteur** | L'autorisation, puis l'annulation du même `transactionId` |
| **Ce que fait l'émetteur** | 1. Il accepte et **réserve** 42,00 MAD. 2. Il reçoit l'annulation et **libère** 42,00 MAD |
| **Pourquoi** | Sans l'annulation, l'argent du client resterait bloqué pour un paiement que le commerçant croit refusé |
| **Résultat** | `REFUSEE` / `BANQUE_INDISPONIBLE` côté commerçant, `ANNULEE` chez l'émetteur. Montant réservé du compte : identique avant et après |

**Logs** (`876873fc-f1f2-4c5c-a71c-bafb6bd2090b`)

```text
switch   16:53:51.595 WARN FaultModeService : fault=REPONSE_PERDUE applied to issuer authorization
issuer   16:53:51.646 INFO CardServiceClient : Vérification de carte : result=OK cardId=8ae00f52-747c-4d67-9f3d-46b7b93a8652 en 26 ms
issuer   16:53:51.687 INFO AuthorizationService : Montant réservé sur le compte : 4200 centimes
issuer   16:53:51.701 INFO CardOperationPublisher : Événement card.operation.recorded ajouté à l'outbox : type=AUTHORIZATION status=AUTORISEE
issuer   16:53:51.707 INFO AuthorizationService : Décision : status=AUTORISEE refusalCode=null
switch   16:53:51.719 WARN SwitchAuthorizationService : issuer-service authorization timed out; sending reversal
issuer   16:53:51.835 INFO CardOperationPublisher : Événement card.operation.recorded ajouté à l'outbox : type=REVERSAL status=ANNULEE
issuer   16:53:51.836 INFO ReversalService : Paiement annulé : 4200 centimes libérés
```

À montrer : « Montant réservé » puis « centimes libérés », pour le même montant.

**En base** : deux lignes dans `ledger_entries`, `DEBIT` 4200 et `REVERSAL` 4200. Le `DEBIT` n'est pas effacé :
l'historique garde les deux.

**Zipkin** : deux traces de l'émetteur pour le même `transactionId`, l'autorisation puis `/reversal`.

![Les trois traces du paiement](captures/CFL-104/REPONSE_PERDUE-zipkin-liste.png)
![L'autorisation : l'émetteur a bien répondu, après la vérification par card-service](captures/CFL-104/REPONSE_PERDUE-zipkin-autorisation.png)
![L'annulation](captures/CFL-104/REPONSE_PERDUE-zipkin-annulation.png)

**Variante, paiement en ligne (`ECOMMERCE`)** : l'émetteur en est encore à demander l'OTP, donc rien n'est réservé.
L'annulation rend ce code inutilisable (`74078aa4-3361-4599-b2fa-55e0e8440e30`) :

```text
switch   16:53:52.620 WARN FaultModeService : fault=REPONSE_PERDUE applied to issuer authorization
issuer   16:53:52.691 INFO CardServiceClient : Vérification de carte : result=OK cardId=8ae00f52-747c-4d67-9f3d-46b7b93a8652 en 40 ms
issuer   16:53:52.729 INFO AuthorizationService : OTP demandé, valable jusqu'à 2026-12-20T16:58:52.692137918Z
issuer   16:53:52.734 INFO AuthorizationService : Décision : status=OTP_REQUIRED refusalCode=null
switch   16:53:52.766 WARN SwitchAuthorizationService : issuer-service authorization timed out; sending reversal
issuer   16:53:52.828 INFO ReversalService : Paiement annulé pendant l'attente de l'OTP : rien n'était réservé
```

---

## Fiche 4 — MESSAGE_DUPLIQUE

| | |
|---|---|
| **Panne** | Le switch envoie deux fois la même autorisation |
| **Ce que reçoit l'émetteur** | Deux demandes avec le même `transactionId` |
| **Ce que fait l'émetteur** | 1ʳᵉ : il vérifie la carte, réserve et accepte. 2ᵉ : il retrouve le `transactionId` et **renvoie la réponse enregistrée**, sans rien refaire |
| **Pourquoi** | `transaction_id` est la clé primaire de `authorizations`, et `(operation_id, entry_type)` est unique dans `ledger_entries` : même deux demandes simultanées ne peuvent pas réserver deux fois |
| **Résultat** | `AUTORISEE`. Réservé **une seule fois** : 42,00 MAD, pas 84,00 |

**Logs** (`97a5764a-e8db-4a84-990e-5f7a5c025659`)

```text
switch   16:53:45.488 WARN FaultModeService : fault=MESSAGE_DUPLIQUE applied to issuer authorization
issuer   16:53:45.555 INFO CardServiceClient : Vérification de carte : result=OK cardId=4b86fb37-257e-484f-9d29-cb7537a310e5 en 35 ms
issuer   16:53:45.595 INFO AuthorizationService : Montant réservé sur le compte : 4200 centimes
issuer   16:53:45.617 INFO CardOperationPublisher : Événement card.operation.recorded ajouté à l'outbox : type=AUTHORIZATION status=AUTORISEE
issuer   16:53:45.628 INFO AuthorizationService : Décision : status=AUTORISEE refusalCode=null
issuer   16:53:45.675 INFO AuthorizationService : Demande en double : réponse enregistrée renvoyée (status=AUTORISEE)
```

À montrer : une seule ligne « Montant réservé », puis « Demande en double ».

**En base** : une seule ligne `DEBIT` pour ce `transactionId`.

**Zipkin** : deux traces de l'émetteur. La 1ʳᵉ a 3 spans (avec `card-service`) et dure 125 ms. La 2ᵉ a un seul
span et dure 19 ms : la carte n'est même pas revérifiée.

![Le switch et les deux appels à l'émetteur](captures/CFL-104/MESSAGE_DUPLIQUE-zipkin-liste.png)

---

## Fiche 5 — card-service arrêté

Ce n'est pas une panne du mode enseignant : c'est la dépendance propre à l'équipe C.

| | |
|---|---|
| **Panne** | `card-service` ne répond pas. Pour la jouer : `docker compose --env-file .env stop card-service` |
| **Ce que reçoit l'émetteur** | L'autorisation, normalement |
| **Ce que fait l'émetteur** | Il ne peut pas vérifier la carte (statut, CVV, expiration) : il **refuse**, et enregistre ce refus |
| **Pourquoi** | Accepter sans vérifier laisserait passer une carte bloquée ou volée |
| **Résultat** | `REFUSEE` / `BANQUE_INDISPONIBLE` en 252 ms. Rien réservé |

**Logs** (`bd78e87e-acf4-4531-aa4e-82d0da1624d4`)

```text
issuer   16:55:57.522 WARN CardServiceClient : Vérification de carte impossible (ResourceAccessException) après 8 ms
issuer   16:55:57.534 INFO AuthorizationService : Décision : status=REFUSEE refusalCode=BANQUE_INDISPONIBLE
```

À montrer : même code de refus que la fiche 2, mais ici **l'émetteur a répondu lui-même** : il a une ligne
« Décision », et le switch n'a aucune ligne `WARN`. Le nom entre parenthèses dépend de la façon dont l'appel échoue
(connexion refusée ici ; il peut changer sur l'environnement commun, où `card-service` est trouvé par Eureka).

**Zipkin** : la trace de l'émetteur est marquée en erreur ; c'est son appel à `card-service` qui échoue.

![La trace en erreur](captures/CFL-104/CARD-SERVICE-ARRETE-zipkin-liste.png)
![L'appel à card-service en échec](captures/CFL-104/CARD-SERVICE-ARRETE-zipkin-detail.png)

Remettre en marche : `docker compose --env-file .env start card-service`.

---

## Où est le code

| Comportement | Classe de `issuer-service` | Ticket |
|---|---|---|
| Décision, doublon, carte non vérifiable | `authorization/service/AuthorizationService` | CFL-74, CFL-89 |
| Annulation, aussi avant l'autorisation | `authorization/service/ReversalService` | CFL-88 |
| Appel à `card-service` et son délai (500 ms) | `authorization/client/CardServiceClient` | CFL-74 |
| `transactionId` dans les logs et Zipkin | `authorization/web/AuthorizationController` | CFL-54 |
