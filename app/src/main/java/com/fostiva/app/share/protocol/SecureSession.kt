package com.fostiva.app.share.protocol

/** Résultat d'une poignée de main réussie : canal chiffré prêt + identité du pair. */
class SecureSession(val channel: SecureChannel, val peer: PeerInfo)