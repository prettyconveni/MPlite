package io.github.abdurazaaqmohammed.feature.apk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public class SecurityScanReportTest {

    private static final int OK_SIG = ApkSignatureInfo.STATUS_VERIFIED;
    private static final int NO_SIG = ApkSignatureInfo.STATUS_NOT_SIGNED;
    private static final int BAD_SIG = ApkSignatureInfo.STATUS_INVALID;
    private static final int UNKNOWN_SIG = ApkSignatureInfo.STATUS_UNKNOWN;
    private static final int SAME_SIGNER = ApkInstallAnalysis.SIGNER_SAME;
    private static final int OTHER_SIGNER = ApkInstallAnalysis.SIGNER_DIFFERENT;
    private static final int UNKNOWN_SIGNER = ApkInstallAnalysis.SIGNER_UNKNOWN;
    private static final List<String> NO_PROTECTION = Collections.emptyList();

    private static List<SecurityScanReport.ReasonCode> codes(SecurityScanReport r) {
        List<SecurityScanReport.ReasonCode> out = new ArrayList<>();
        for (SecurityScanReport.Reason reason : r.reasons) out.add(reason.code);
        return out;
    }

    @Test
    public void cleanApkStaysLow() {
        SecurityScanReport r = SecurityScanReport.build(
                OK_SIG, SAME_SIGNER, NO_PROTECTION, 0, 0, false, false);
        assertEquals(SecurityScanReport.Level.LOW, r.level);
        assertEquals(0, r.score);
        assertTrue(r.reasons.isEmpty());
    }

    @Test
    public void unsignedApkIsHigh() {
        SecurityScanReport r = SecurityScanReport.build(
                NO_SIG, SAME_SIGNER, NO_PROTECTION, 0, 0, false, false);
        assertEquals(SecurityScanReport.Level.HIGH, r.level);
        assertEquals(SecurityScanReport.PENALTY_NOT_SIGNED, r.score);
        assertEquals(Collections.singletonList(SecurityScanReport.ReasonCode.UNSIGNED),
                codes(r));
    }

    @Test
    public void invalidSignatureOutweighsUnsigned() {
        SecurityScanReport r = SecurityScanReport.build(
                BAD_SIG, SAME_SIGNER, NO_PROTECTION, 0, 0, false, false);
        assertEquals(SecurityScanReport.Level.HIGH, r.level);
        assertEquals(SecurityScanReport.PENALTY_INVALID_SIGNATURE, r.score);
        assertEquals(Collections.singletonList(
                SecurityScanReport.ReasonCode.INVALID_SIGNATURE), codes(r));
    }

    @Test
    public void unverifiableSignatureAloneStaysLow() {
        SecurityScanReport r = SecurityScanReport.build(
                UNKNOWN_SIG, SAME_SIGNER, NO_PROTECTION, 0, 0, false, false);
        assertEquals(SecurityScanReport.Level.LOW, r.level);
        assertEquals(SecurityScanReport.PENALTY_UNKNOWN_SIGNATURE, r.score);
        assertEquals(Collections.singletonList(
                SecurityScanReport.ReasonCode.UNVERIFIED_SIGNATURE), codes(r));
    }

    @Test
    public void differentSignerAloneStaysMedium() {
        SecurityScanReport r = SecurityScanReport.build(
                OK_SIG, OTHER_SIGNER, NO_PROTECTION, 0, 0, false, false);
        assertEquals(SecurityScanReport.Level.MEDIUM, r.level);
        assertEquals(SecurityScanReport.PENALTY_DIFFERENT_SIGNER, r.score);
        assertEquals(Collections.singletonList(
                SecurityScanReport.ReasonCode.DIFFERENT_SIGNER), codes(r));
    }

    @Test
    public void differentSignerWithUnsignedApkIsHigh() {
        SecurityScanReport r = SecurityScanReport.build(
                NO_SIG, OTHER_SIGNER, NO_PROTECTION, 0, 0, false, false);
        assertEquals(SecurityScanReport.Level.HIGH, r.level);
    }

    @Test
    public void protectionAddsReason() {
        SecurityScanReport r = SecurityScanReport.build(
                OK_SIG, SAME_SIGNER,
                Collections.singletonList("360 jiagu"), 0, 0, false, false);
        assertEquals(SecurityScanReport.Level.MEDIUM, r.level);
        assertEquals(SecurityScanReport.PENALTY_PROTECTED, r.score);
        assertEquals(Collections.singletonList(SecurityScanReport.ReasonCode.PACKER),
                codes(r));
        assertEquals(Collections.singletonList("360 jiagu"), r.reasons.get(0).names);
        assertEquals(1, r.reasons.get(0).count);
    }

    @Test
    public void highPermissionsCapApplies() {
        SecurityScanReport capped = SecurityScanReport.build(
                OK_SIG, SAME_SIGNER, NO_PROTECTION, 5, 0, false, false);
        assertEquals(SecurityScanReport.CAP_HIGH_PERMISSIONS, capped.score);
        assertEquals(SecurityScanReport.Level.MEDIUM, capped.level);

        SecurityScanReport belowCap = SecurityScanReport.build(
                OK_SIG, SAME_SIGNER, NO_PROTECTION, 2, 0, false, false);
        assertEquals(2 * SecurityScanReport.PENALTY_PER_HIGH_PERMISSION,
                belowCap.score);
    }

    @Test
    public void mediumPermissionsCapApplies() {
        SecurityScanReport capped = SecurityScanReport.build(
                OK_SIG, SAME_SIGNER, NO_PROTECTION, 0, 7, false, false);
        assertEquals(SecurityScanReport.CAP_MEDIUM_PERMISSIONS, capped.score);
        assertEquals(SecurityScanReport.Level.LOW, capped.level);
    }

    @Test
    public void permissionReasonsCarryCounts() {
        SecurityScanReport one = SecurityScanReport.build(
                OK_SIG, SAME_SIGNER, NO_PROTECTION, 1, 0, false, false);
        assertEquals(SecurityScanReport.ReasonCode.HIGH_PERMISSIONS, one.reasons.get(0).code);
        assertEquals(1, one.reasons.get(0).count);
        SecurityScanReport many = SecurityScanReport.build(
                OK_SIG, SAME_SIGNER, NO_PROTECTION, 3, 1, false, false);
        assertEquals(3, many.reasons.get(0).count);
        assertEquals(SecurityScanReport.ReasonCode.MEDIUM_PERMISSIONS,
                many.reasons.get(1).code);
        assertEquals(1, many.reasons.get(1).count);
    }

    @Test
    public void reasonsFollowSignatureSignerProtectionPermissionOrder() {
        SecurityScanReport r = SecurityScanReport.build(
                NO_SIG, OTHER_SIGNER, Arrays.asList("packer"), 2, 1, true, true);
        assertEquals(Arrays.asList(
                SecurityScanReport.ReasonCode.UNSIGNED,
                SecurityScanReport.ReasonCode.DIFFERENT_SIGNER,
                SecurityScanReport.ReasonCode.DEBUG_CERT,
                SecurityScanReport.ReasonCode.V1_ONLY,
                SecurityScanReport.ReasonCode.PACKER,
                SecurityScanReport.ReasonCode.HIGH_PERMISSIONS,
                SecurityScanReport.ReasonCode.MEDIUM_PERMISSIONS), codes(r));
        assertEquals(SecurityScanReport.PENALTY_NOT_SIGNED
                        + SecurityScanReport.PENALTY_DIFFERENT_SIGNER
                        + SecurityScanReport.PENALTY_DEBUG_CERT
                        + SecurityScanReport.PENALTY_V1_ONLY
                        + SecurityScanReport.PENALTY_PROTECTED
                        + 2 * SecurityScanReport.PENALTY_PER_HIGH_PERMISSION
                        + SecurityScanReport.PENALTY_PER_MEDIUM_PERMISSION,
                r.score);
        assertEquals(SecurityScanReport.Level.HIGH, r.level);
    }

    @Test
    public void nullProtectionListTreatedAsNone() {
        SecurityScanReport r = SecurityScanReport.build(
                OK_SIG, SAME_SIGNER, null, 0, 0, false, false);
        assertEquals(SecurityScanReport.Level.LOW, r.level);
        assertEquals(0, r.score);
        assertTrue(r.reasons.isEmpty());
    }

    @Test
    public void packerReasonCarriesAllNames() {
        SecurityScanReport r = SecurityScanReport.build(
                OK_SIG, SAME_SIGNER,
                Arrays.asList("jiagu", "dexguard", "bangcle"), 0, 0, false, false);
        assertEquals(1, r.reasons.size());
        assertEquals(SecurityScanReport.ReasonCode.PACKER, r.reasons.get(0).code);
        assertEquals(Arrays.asList("jiagu", "dexguard", "bangcle"), r.reasons.get(0).names);
        assertEquals(3, r.reasons.get(0).count);
    }

    @Test
    public void scoreBoundariesMatchLevelThresholds() {
        // 50 (unsigned) is exactly the HIGH threshold, and is a signer component.
        SecurityScanReport r = SecurityScanReport.build(
                NO_SIG, SAME_SIGNER, NO_PROTECTION, 0, 0, false, false);
        assertEquals(SecurityScanReport.SCORE_HIGH, r.score);
        assertEquals(SecurityScanReport.Level.HIGH, r.level);
        // 20 (protection) is exactly the MEDIUM threshold.
        SecurityScanReport boundary = SecurityScanReport.build(
                OK_SIG, SAME_SIGNER, Collections.singletonList("packer"), 0, 0, false, false);
        assertEquals(SecurityScanReport.SCORE_MEDIUM, boundary.score);
        assertEquals(SecurityScanReport.Level.MEDIUM, boundary.level);
    }

    @Test
    public void sameSignerVerifiedPackerPlusHighPermissionsStaysMedium() {
        // 20 (packer) + 30 (3 high perms, capped) = 50, but a verified
        // same-signer update caps at MEDIUM regardless of score.
        SecurityScanReport r = SecurityScanReport.build(
                OK_SIG, SAME_SIGNER,
                Collections.singletonList("packer"), 3, 0, false, false);
        assertEquals(50, r.score);
        assertEquals(SecurityScanReport.Level.MEDIUM, r.level);
    }

    @Test
    public void packerPlusPermissionsWithoutSignerIssueStaysMedium() {
        // 20 + 30 + 9 = 59 with no signer component (fresh install, signer
        // unknown): HIGH additionally requires a signer component.
        SecurityScanReport r = SecurityScanReport.build(
                OK_SIG, UNKNOWN_SIGNER,
                Collections.singletonList("packer"), 3, 3, false, false);
        assertEquals(59, r.score);
        assertEquals(SecurityScanReport.Level.MEDIUM, r.level);
    }

    @Test
    public void differentSignerPlusPermissionsReachesHigh() {
        // 30 (different signer) + 20 (2 high perms) = 50 with a signer component.
        SecurityScanReport r = SecurityScanReport.build(
                OK_SIG, OTHER_SIGNER, NO_PROTECTION, 2, 0, false, false);
        assertEquals(SecurityScanReport.SCORE_HIGH, r.score);
        assertEquals(SecurityScanReport.Level.HIGH, r.level);
    }

    @Test
    public void unsignedPlusPermissionsIsHigh() {
        SecurityScanReport r = SecurityScanReport.build(
                NO_SIG, UNKNOWN_SIGNER, NO_PROTECTION, 1, 0, false, false);
        assertEquals(SecurityScanReport.PENALTY_NOT_SIGNED
                + SecurityScanReport.PENALTY_PER_HIGH_PERMISSION, r.score);
        assertEquals(SecurityScanReport.Level.HIGH, r.level);
        assertEquals(Arrays.asList(
                SecurityScanReport.ReasonCode.UNSIGNED,
                SecurityScanReport.ReasonCode.HIGH_PERMISSIONS), codes(r));
    }

    @Test
    public void debugCertAloneStaysMedium() {
        SecurityScanReport r = SecurityScanReport.build(
                OK_SIG, UNKNOWN_SIGNER, NO_PROTECTION, 0, 0, true, false);
        assertEquals(SecurityScanReport.PENALTY_DEBUG_CERT, r.score);
        assertEquals(SecurityScanReport.Level.MEDIUM, r.level);
        assertEquals(Collections.singletonList(SecurityScanReport.ReasonCode.DEBUG_CERT),
                codes(r));
    }

    @Test
    public void debugCertPlusDifferentSignerIsHigh() {
        // 20 (debug cert, a signer component) + 30 (different signer) = 50.
        SecurityScanReport r = SecurityScanReport.build(
                OK_SIG, OTHER_SIGNER, NO_PROTECTION, 0, 0, true, false);
        assertEquals(SecurityScanReport.SCORE_HIGH, r.score);
        assertEquals(SecurityScanReport.Level.HIGH, r.level);
    }

    @Test
    public void debugCertAndV1OnlyWeightsApplyWithoutReachingHigh() {
        SecurityScanReport r = SecurityScanReport.build(
                OK_SIG, UNKNOWN_SIGNER, NO_PROTECTION, 0, 0, true, true);
        assertEquals(SecurityScanReport.PENALTY_DEBUG_CERT
                + SecurityScanReport.PENALTY_V1_ONLY, r.score);
        assertEquals(SecurityScanReport.Level.MEDIUM, r.level);
    }

    @Test
    public void v1OnlyAloneStaysLow() {
        SecurityScanReport r = SecurityScanReport.build(
                OK_SIG, SAME_SIGNER, NO_PROTECTION, 0, 0, false, true);
        assertEquals(SecurityScanReport.PENALTY_V1_ONLY, r.score);
        assertEquals(SecurityScanReport.Level.LOW, r.level);
        assertEquals(Collections.singletonList(SecurityScanReport.ReasonCode.V1_ONLY),
                codes(r));
    }

    @Test
    public void unknownStatusIntIsUnverifiedAndNotASignerComponent() {
        SecurityScanReport alone = SecurityScanReport.build(
                999, SAME_SIGNER, NO_PROTECTION, 0, 0, false, false);
        assertEquals(SecurityScanReport.PENALTY_UNKNOWN_SIGNATURE, alone.score);
        assertEquals(SecurityScanReport.Level.LOW, alone.level);
        assertEquals(Collections.singletonList(
                SecurityScanReport.ReasonCode.UNVERIFIED_SIGNATURE), codes(alone));

        // Even a score past the HIGH threshold stays MEDIUM: an unrecognized
        // status is unverified, not a signer component.
        SecurityScanReport loaded = SecurityScanReport.build(
                999, UNKNOWN_SIGNER,
                Collections.singletonList("packer"), 3, 0, false, false);
        assertEquals(SecurityScanReport.Level.MEDIUM, loaded.level);
    }

    @Test
    public void freshInstallUnknownSignerCleanStaysLow() {
        SecurityScanReport r = SecurityScanReport.build(
                OK_SIG, UNKNOWN_SIGNER, NO_PROTECTION, 0, 0, false, false);
        assertEquals(SecurityScanReport.Level.LOW, r.level);
        assertEquals(0, r.score);
        assertTrue(r.reasons.isEmpty());
    }

    @Test
    public void freshInstallUnknownSignerPackerStaysMedium() {
        SecurityScanReport r = SecurityScanReport.build(
                OK_SIG, UNKNOWN_SIGNER,
                Collections.singletonList("packer"), 0, 0, false, false);
        assertEquals(SecurityScanReport.Level.MEDIUM, r.level);
        assertEquals(SecurityScanReport.PENALTY_PROTECTED, r.score);
    }
}
