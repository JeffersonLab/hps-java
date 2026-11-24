package org.hps.recon.tracking.gbl;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.hps.recon.tracking.TrackResidualsData;

/**
 * Leave-one-out (unbiased) residuals of a Kalman track from a single GBL fit around the Kalman smoothed trajectory,
 * with the Kalman kinks as scatterer measurements so the scattering priors are centred on zero total kink.
 * Per hit: r_u = rho sigma^2 / sigma_rho^2 and var_u = sigma^4 / sigma_rho^2, so dchi2 = rho^2 / sigma_rho^2.
 */
public final class GblUnbiasedResiduals {

    public static final double FAILED_RES = -999.;   // r_u when the fit failed or the hit is degenerate
    public static final double FAILED_VAR = -1.;     // var_u likewise

    private GblUnbiasedResiduals() {
    }

    /**
     * Scatterer measurements per millepede ID: minus the reference kinks in GBL's curvilinear frame,
     * u = -lambda kink, v = -phi kink * cos(lambda). Missing kinks (or -999) count as zero.
     */
    public static Map<Integer, double[]> referenceKinks(List<GBLStripClusterData> strips, Map<Integer, Double> phiKinks,
            Map<Integer, Double> lambdaKinks) {
        Map<Integer, double[]> m = new HashMap<Integer, double[]>();
        for (GBLStripClusterData s : strips) {
            double phi = phiKinks.getOrDefault(s.getId(), 0.), lam = lambdaKinks.getOrDefault(s.getId(), 0.);
            if (phi < -998) phi = 0.;
            if (lam < -998) lam = 0.;
            m.put(s.getId(), new double[] {-lam, -phi * Math.cos(s.getTrackLambda())});
        }
        return m;
    }

    /** Millepede ID -> {r_u, var_u} for every hit; {FAILED_RES, FAILED_VAR} if the fit failed or the hit is degenerate. */
    public static Map<Integer, double[]> compute(List<GBLStripClusterData> strips, Map<Integer, Double> phiKinks,
            Map<Integer, Double> lambdaKinks, double bfac) {
        Map<Integer, double[]> out = new TreeMap<Integer, double[]>();
        for (GBLStripClusterData s : strips)
            if (s.getScatterOnly() == 0) out.put(s.getId(), new double[] {FAILED_RES, FAILED_VAR});
        FittedGblTrajectory f = HpsGblRefitter.fit(strips, bfac, false, referenceKinks(strips, phiKinks, lambdaKinks));
        if (f == null) return out;
        for (Map.Entry<Integer, Integer> e : f.getSensorMap().entrySet()) {
            int[] nd = new int[1];
            List<Double> res = new ArrayList<Double>(), measErr = new ArrayList<Double>(),
                    resErr = new ArrayList<Double>(), dw = new ArrayList<Double>();
            f.get_traj().getMeasResults(e.getKey(), nd, res, measErr, resErr, dw);
            if (nd[0] < 1 || !(resErr.get(0) > 0.)) continue;   // scatter-only site, or degenerate: keep the sentinel
            double v = measErr.get(0) * measErr.get(0), sr2 = resErr.get(0) * resErr.get(0);
            out.put(e.getValue(), new double[] {res.get(0) * v / sr2, v * v / sr2});
        }
        return out;
    }

    /** True if any hit carries the failure sentinel. */
    public static boolean anyFailed(Map<Integer, double[]> res) {
        for (double[] x : res.values()) if (x[1] == FAILED_VAR) return true;
        return false;
    }

    /** As KFUnbiasRes: ints = millepede IDs (volume appended), doubles = r_u, floats = var_u. */
    public static TrackResidualsData toResidualsData(int trackerVolume, Map<Integer, double[]> res) {
        List<Integer> ids = new ArrayList<Integer>();
        List<Double> r = new ArrayList<Double>();
        List<Float> var = new ArrayList<Float>();
        for (Map.Entry<Integer, double[]> e : res.entrySet()) {
            ids.add(e.getKey());
            r.add(e.getValue()[0]);
            var.add((float) e.getValue()[1]);
        }
        return new TrackResidualsData(trackerVolume, ids, r, var);
    }
}
