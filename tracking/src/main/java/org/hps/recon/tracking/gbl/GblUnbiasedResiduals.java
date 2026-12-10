package org.hps.recon.tracking.gbl;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.hps.recon.tracking.TrackResidualsData;

/**
 * Unbiased residuals of a Kalman track from a single GBL fit around the Kalman smoothed trajectory,
 * with the Kalman kinks as refKinks so the scattering priors are centred on zero total kink.
 * Per hit: r_u = rho sigma^2 / sigma_rho^2 and var_u = sigma^4 / sigma_rho^2, so dchi2 = rho^2 / sigma_rho^2.
 * The above formulas extract the unbiased residual from the biased residual and its error, given a linear
 * least-squares GBL fit. 
 */
public final class GblUnbiasedResiduals {

    public static final double FAILED_RES = -999.;   // r_u when the fit failed
    public static final double FAILED_VAR = -1.;     // var_u likewise

    private GblUnbiasedResiduals() {
    }

    /**
     * Scatterer measurements per millepede ID: negative of the reference kinks,
     * u = -lambda kink, v = -phi kink (GBL's (lambda, phi) offsets). Missing kinks (or -999) count as zero.
     */
    public static Map<Integer, double[]> referenceKinks(List<GBLStripClusterData> strips, Map<Integer, Double> phiKinks,
            Map<Integer, Double> lambdaKinks) {
        Map<Integer, double[]> m = new HashMap<Integer, double[]>();
        for (GBLStripClusterData s : strips) {
            double phi = phiKinks.getOrDefault(s.getId(), 0.);
            double lam = lambdaKinks.getOrDefault(s.getId(), 0.);
            if (phi < -998) phi = 0.;
            if (lam < -998) lam = 0.;
            m.put(s.getId(), new double[] {-lam, -phi});
        }
        return m;
    }

    /**
     * Millepede ID -> {r_u, var_u} for every hit; {FAILED_RES, FAILED_VAR} if the fit failed.
     * fitOut (may be null): fitOut[0] = the fitted trajectory, null if the fit failed.
     */
    public static Map<Integer, double[]> compute(List<GBLStripClusterData> strips, Map<Integer, Double> phiKinks,
            Map<Integer, Double> lambdaKinks, double bfac, FittedGblTrajectory[] fitOut) {
        Map<Integer, double[]> out = new TreeMap<Integer, double[]>();
        for (GBLStripClusterData s : strips)
            if (s.getScatterOnly() == 0) out.put(s.getId(), new double[] {FAILED_RES, FAILED_VAR});
        FittedGblTrajectory f = HpsGblRefitter.fit(strips, bfac, false, referenceKinks(strips, phiKinks, lambdaKinks));
        if (fitOut != null) fitOut[0] = f;
        if (f == null) return out;
        for (Map.Entry<Integer, Integer> e : f.getSensorMap().entrySet()) {
            int[] nd = new int[1]; // number of measurements stored at sensor
            List<Double> res = new ArrayList<Double>();
            List<Double> measErr = new ArrayList<Double>();
            List<Double> resErr = new ArrayList<Double>();
            List<Double> dw = new ArrayList<Double>(); // down-weighting factor, = 1 for standard fit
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
