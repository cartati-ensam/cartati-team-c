# Recharge et paiement simultanés sur une carte prépayée (CFL-124)

> **Problème métier (cahier des charges, §4) :** une recharge et un paiement arrivent en même temps sur une
> carte prépayée : le solde reste-t-il juste ?

**Réponse : oui.** Les deux opérations ne modifient jamais le compte en même temps : la seconde attend la fin de
la première, puis relit le solde.

## Le risque

Sans protection, les deux opérations lisent le même solde, puis la dernière écriture efface l'autre :

| Carte à 500 MAD | Recharge de 300 | Paiement de 200 |
|---|---|---|
| Lecture | solde 500, réservé 0 | solde 500, réservé 0 |
| Écriture | solde 800, réservé 0 | solde **500**, réservé 200 |

La recharge est perdue : il manque 300 MAD au client.

## La protection

1. **Un verrou sur le compte** (`SELECT ... FOR UPDATE`, `AccountRepository.findByIdForUpdate`), gardé jusqu'à la
   fin de la transaction. Les recharges, paiements et débits de compensation passent tous par lui.
2. **Une seule transaction par opération** : solde, réservation et écritures du journal (`ledger_entries`) sont
   enregistrés ensemble, ou pas du tout.
3. **Deux filets de sécurité** : le numéro de version du compte (`@Version`) refuse une écriture faite sur un solde
   périmé, et la base refuse une carte prépayée négative (migration `V2`) ou dont le réservé dépasse le solde (`V8`).

La recharge verrouille deux comptes (source et carte), toujours le plus petit identifiant d'abord : deux recharges
croisées ne peuvent pas se bloquer.

## Ce que voit le client

Carte à 100 MAD, recharge de 200 et paiement de 250 :

| Premier servi | Paiement | Solde | Réservé | Disponible |
|---|---|---|---|---|
| La recharge | accepté | 300 | 250 | 50 |
| Le paiement | refusé, `SOLDE_INSUFFISANT` | 300 | 0 | 300 |

L'ordre change la réponse au paiement, jamais la justesse du solde. Après un refus, le client peut refaire un
paiement : la recharge est là.

**Limite :** un paiement n'attend pas le compte plus de 500 ms (`cartati.response-time.lock-timeout`, CFL-89).
Au-delà, il est refusé avec `BANQUE_INDISPONIBLE` et rien n'est réservé.

## La preuve

Tests automatiques sur un vrai PostgreSQL, dans `AccountConcurrencyTest` :

| Test | Ce qu'il vérifie |
|---|---|
| `a_top_up_and_a_payment_at_once_are_both_counted` (10 fois) | les deux comptent : solde 800, réservé 200 |
| `a_payment_that_comes_just_after_the_top_up_can_spend_its_money` | la recharge passe d'abord : paiement accepté |
| `a_payment_that_comes_just_before_the_top_up_is_refused_and_the_top_up_is_kept` | le paiement passe d'abord : refusé, recharge gardée |
| `many_top_ups_payments_and_captures_at_once_leave_a_right_prepaid_balance` | 5 recharges, 5 paiements et 5 débits de compensation : solde exact et égal au journal |

Contrôle fait le 2026-12-20 : verrou et `@Version` retirés, le premier test échoue 10 fois sur 10 (solde trouvé : 500 au
lieu de 800 le plus souvent).

```bash
cd backend && ./mvnw -pl issuer-service -am test -Dtest=AccountConcurrencyTest -Dsurefire.failIfNoSpecifiedTests=false
```
