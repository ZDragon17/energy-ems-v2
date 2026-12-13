package com.energy.dashboard.service;

/** Evidence references for a simulation rehearsal or an operator's on-site attestation. */
public record SiteCommissioningRequest(String mode, String configFingerprint, String pointsRef,
                                       String meteringRef, String notificationRef, String pcsSemantics) {
}
