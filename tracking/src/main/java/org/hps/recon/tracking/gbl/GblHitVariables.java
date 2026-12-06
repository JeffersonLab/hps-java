package org.hps.recon.tracking.gbl;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;

import org.apache.commons.math3.util.Pair;
import org.hps.recon.tracking.FittedRawTrackerHit;
import org.hps.recon.tracking.gbl.matrix.Vector;
import org.lcsim.detector.tracker.silicon.HpsSiSensor;
import org.lcsim.event.LCRelation;
import org.lcsim.event.RawTrackerHit;
import org.lcsim.event.Track;
import org.lcsim.event.TrackerHit;
import org.lcsim.fit.helicaltrack.HelicalTrackFit;

import hep.physics.matrix.SymmetricMatrix;
import hep.physics.vec.BasicHep3Vector;
import hep.physics.vec.Hep3Vector;
import hep.physics.vec.VecOp;

/**
 * Per-hit variables of a Kalman track from the GBL fit with the Kalman kinks: hit info, hit swaps and
 * leave-one-out shifts.
 */
public final class GblHitVariables {

    public static final double NONE = -999.;
    static final double UNPREDICTABLE_1MH = 1e-6;   // 1-h below which the rest of the track cannot predict the hit
    public static final double CAND_CHI2 = 50.;     // swap-candidate threshold: chi2_j against the LOO prediction
    // per-hit status of robust()
    public static final int OK = 0, NO_STRIP_DATA = 1, FIT_FAILED = 2, DEGENERATE = 3, STRAIGHT = 4, PERIGEE_FAILED = 5;

    private GblHitVariables() {
    }

    /** Raw hit -> its first pulse fit in fits (as hpstr). */
    public static Map<RawTrackerHit, LCRelation> firstFits(List<LCRelation> fits) {
        Map<RawTrackerHit, LCRelation> firstFit = new IdentityHashMap<RawTrackerHit, LCRelation>();
        for (LCRelation rel : fits) firstFit.putIfAbsent(FittedRawTrackerHit.getRawTrackerHit(rel), rel);
        return firstFit;
    }

    /** Strip hit -> number of tracks of the collection using it. */
    public static Map<TrackerHit, Integer> hitUse(List<Track> tracks) {
        Map<TrackerHit, Integer> nUse = new IdentityHashMap<TrackerHit, Integer>();
        for (Track trk : tracks)
            for (TrackerHit h : trk.getTrackerHits()) nUse.merge(h, 1, Integer::sum);
        return nUse;
    }

    /** {time, rawCharge, nStrips, nUse} of a strip hit; rawCharge = sum of its raw hits' first pulse-fit amplitudes. */
    public static double[] hitInfo(TrackerHit h, Map<RawTrackerHit, LCRelation> firstFit, Map<TrackerHit, Integer> nUse) {
        List<RawTrackerHit> raw = h.getRawHits();
        double q = 0.;
        for (RawTrackerHit r : raw) {
            LCRelation f = firstFit.get(r);
            if (f != null) q += FittedRawTrackerHit.getAmp(f);
        }
        return new double[] {h.getTime(), q, raw.size(), nUse.getOrDefault(h, 0)};
    }

    /**
     * Track -> (millepede ID -> {time, rawCharge, nStrips, shared}) for every track of the collection; shared = hit used
     * by another track.
     */
    public static Map<Track, SortedMap<Integer, double[]>> hitInfo(List<Track> tracks,
            Map<RawTrackerHit, LCRelation> firstFit, Map<TrackerHit, Integer> nUse) {
        Map<Track, SortedMap<Integer, double[]>> out = new IdentityHashMap<Track, SortedMap<Integer, double[]>>();
        for (Track trk : tracks) {
            SortedMap<Integer, double[]> m = new TreeMap<Integer, double[]>();
            for (TrackerHit h : trk.getTrackerHits()) {
                List<RawTrackerHit> raw = h.getRawHits();
                int mpid = ((HpsSiSensor) raw.get(0).getDetectorElement()).getMillepedeId();
                double[] hi = hitInfo(h, firstFit, nUse);
                hi[3] = 0;
                if (nUse.get(h) > 1) hi[3] = 1;
                m.put(mpid, hi);
            }
            out.put(trk, m);
        }
        return out;
    }

    // copies of the strips with the first measured site at arc firstHitArc from the reference point; site
    // spacings kept. The stored origin-to-first-site arc has a charge-dependent sign and is too long relative 
    // to the path length used in Kalman tracking
    public static List<GBLStripClusterData> copyWithFirstArc(List<GBLStripClusterData> strips, double firstHitArc) {
        double shift = Math.abs(strips.get(0).getPath3D()) - strips.get(0).getPath3D();
        if (firstHitArc > 0.) {
            for (GBLStripClusterData s : strips) {
                if (s.getScatterOnly() == 0) {
                    shift = firstHitArc - s.getPath3D();
                    break;
                }
            }
        }
        List<GBLStripClusterData> out = new ArrayList<GBLStripClusterData>(strips.size());
        for (GBLStripClusterData s : strips) {
            GBLStripClusterData c = new GBLStripClusterData(s);
            c.setPath3D(s.getPath3D() + shift);
            // Corrects track position if it is stored off of the sensor plane, by sliding it along the track onto the plane.
            Hep3Vector p = s.getTrackPos(), d = s.getTrackDirection();
            double t = p.z() / VecOp.dot(d, s.getW());
            c.setTrackPos(new BasicHep3Vector(p.x() + t * VecOp.dot(d, s.getU()), p.y() - t * VecOp.dot(d, s.getV()), 0.));
            out.add(c);
        }
        return out;
    }

    // plain copies of the strips (refits modify them)
    private static List<GBLStripClusterData> copy(List<GBLStripClusterData> strips) {
        List<GBLStripClusterData> out = new ArrayList<GBLStripClusterData>(strips.size());
        for (GBLStripClusterData s : strips) out.add(new GBLStripClusterData(s));
        return out;
    }

    /**
     * Millepede ID -> {gain, altChi2, bestV, bestSigma} for hits with an unbiased residual and other hits on the sensor
     * (others: millepede ID -> {v, sigma} of the other hits). u_hat = m - r_u, sigma_pred^2 = var_u - sigma^2,
     * chi2_j = (v_j - u_hat)^2 / (sigma_j^2 + sigma_pred^2), gain = dchi2 - min_j chi2_j. candOut (may be null):
     * millepede ID -> {index in others, chi2_j} of every other hit with chi2_j < CAND_CHI2.
     */
    public static Map<Integer, double[]> swap(List<GBLStripClusterData> strips, Map<Integer, double[]> res,
            Map<Integer, List<double[]>> others, Map<Integer, List<double[]>> candOut) {
        Map<Integer, double[]> out = new TreeMap<Integer, double[]>();
        for (GBLStripClusterData s : strips) {
            double[] r = res.get(s.getId());
            List<double[]> cand = others.get(s.getId());
            if (s.getScatterOnly() != 0 || r == null || !(r[1] > 0.) || cand == null || cand.isEmpty()) continue;
            double v = s.getMeasErr() * s.getMeasErr();
            double sp2 = r[1] - v;
            if (v / r[1] < UNPREDICTABLE_1MH || !(sp2 > 0.)) continue;   // 1 - h = V / var_u
            double uHat = s.getMeas() - r[0];
            double best = Double.POSITIVE_INFINITY;
            double[] bc = null;
            List<double[]> road = new ArrayList<double[]>();
            for (int j = 0; j < cand.size(); j++) {
                double[] c = cand.get(j);
                double chi2 = (c[0] - uHat) * (c[0] - uHat) / (c[1] * c[1] + sp2);
                if (chi2 < CAND_CHI2) road.add(new double[] {j, chi2});
                if (chi2 < best) {
                    best = chi2;
                    bc = c;
                }
            }
            if (candOut != null) candOut.put(s.getId(), road);
            if (bc == null) continue;   // every chi2_j NaN
            out.put(s.getId(), new double[] {r[0] * r[0] / r[1] - best, best, bc[0], bc[1]});
        }
        return out;
    }

    /**
     * Millepede ID -> {status, K[5], da[5], dchi2Hit, dchi2Kink} for every hit with a measurement. Perigee a = (d0, phi0,
     * omega, z0, tanl): Kalman AtIP. K = da/dm from a refit with the hit moved by delta; 
     * da = change of a when the hit is removed, dchi2Hit/Kink = the measurement and kink
     * parts of that removal's dchi2 (NONE if the removal refit failed). 
     * swapOut = {da[5], dchi2, sigma_j} with the best swap (swaps entry of bestMpid) applied: perigee change, chi2
     * change and the swapped-in hit's sigma; NONE if bestMpid < 0 or the swap refit failed.
     * strips: prepared with copyWithFirstArc.
     */
    public static Map<Integer, double[]> robust(List<GBLStripClusterData> strips, Map<Integer, Double> phiK,
            Map<Integer, Double> lamK, double bfac, double bfield, HelicalTrackFit atIP, Map<Integer, double[]> res,
            Map<Integer, double[]> swaps, int bestMpid, double[] swapOut) {
        Map<Integer, double[]> out = new TreeMap<Integer, double[]>();
        Arrays.fill(swapOut, NONE);
        List<GBLStripClusterData> base = copy(strips);
        FittedGblTrajectory full = null;
        double[] p0 = null;
        int status = OK;
        if (atIP.curvature() == 0.) {
            status = STRAIGHT;   // TrackUtils.getParametersAtNewRefPoint fails on straight helices
        } else {
            full = fit(base, phiK, lamK, bfac);
            if (full == null) status = FIT_FAILED;
            else p0 = perigee(full, atIP, bfield);
            if (full != null && p0 == null) status = PERIGEE_FAILED;
        }
        double[] split0 = null;
        if (status == OK) split0 = chi2Split(full);

        for (int k = 0; k < base.size(); k++) {
            GBLStripClusterData s = base.get(k);
            if (s.getScatterOnly() != 0) continue;
            double[] out_row = new double[13];
            Arrays.fill(out_row, NONE);
            out_row[0] = status;
            out.put(s.getId(), out_row);
            if (status != OK) continue;
            double[] r = res.get(s.getId());
            if (r == null || !(r[1] > 0.) || s.getMeasErr() * s.getMeasErr() / r[1] < UNPREDICTABLE_1MH)
                out_row[0] = DEGENERATE;

            // K: refit with the hit moved by delta
            double delta = s.getMeasErr(); 
            List<GBLStripClusterData> refit = copy(base);
            refit.get(k).setMeas(s.getMeas() + delta);
            FittedGblTrajectory f = fit(refit, phiK, lamK, bfac);
            if (f == null) {
                out_row[0] = FIT_FAILED;
                continue;
            }
            double[] p = perigee(f, atIP, bfield);
            if (p == null) {
                out_row[0] = PERIGEE_FAILED;
                continue;
            }
            for (int i = 0; i < 5; i++) out_row[1 + i] = (p[i] - p0[i]) / delta;

            // removal
            refit = copy(base);
            refit.get(k).setScatterOnly(1);
            f = fit(refit, phiK, lamK, bfac);
            if (f == null) continue;
            p = perigee(f, atIP, bfield);
            if (p == null) continue;
            for (int i = 0; i < 5; i++) out_row[6 + i] = p[i] - p0[i];
            double[] split = chi2Split(f);
            out_row[11] = split0[0] - split[0];
            out_row[12] = split0[1] - split[1];
        }

        if (bestMpid < 0 || out.get(bestMpid) == null || out.get(bestMpid)[0] != OK) return out;
        double[] sw = swaps.get(bestMpid);
        List<GBLStripClusterData> refit = copy(base);
        for (GBLStripClusterData s : refit) {
            if (s.getId() == bestMpid) {
                s.setMeas(sw[2]);
                s.setMeasErr(sw[3]);
            }
        }
        FittedGblTrajectory f = fit(refit, phiK, lamK, bfac);
        if (f == null) return out;
        double[] p = perigee(f, atIP, bfield);
        if (p == null) return out;
        for (int i = 0; i < 5; i++) swapOut[i] = p[i] - p0[i];
        swapOut[5] = full.get_chi2() - f.get_chi2();
        swapOut[6] = sw[3];
        return out;
    }

    private static FittedGblTrajectory fit(List<GBLStripClusterData> s, Map<Integer, Double> phiK,
            Map<Integer, Double> lamK, double bfac) {
        return HpsGblRefitter.fit(s, bfac, false, GblUnbiasedResiduals.referenceKinks(s, phiK, lamK));
    }

    // corrected perigee (d0, phi0, omega, z0, tanl) at the GBL reference point (label 1, s = 0 = AtIP perigee); null if failed
    private static double[] perigee(FittedGblTrajectory f, HelicalTrackFit atIP, double bfield) {
        Pair<double[], SymmetricMatrix> pc = f.getCorrectedPerigeeParameters(atIP, 1, bfield);
        if (pc == null) return null;
        return pc.getFirst();
    }

    /**
     * {a[5], C[15]} of the fit at the GBL reference point (label 1 = AtIP perigee, reference point of atIP): perigee
     * (d0, phi0, omega, z0, tanl) and its covariance, lower triangle in that order (as LCIO). null if atIP is straight
     * or the perigee transform failed. The strips must be prepared with copyWithFirstArc.
     */
    public static double[] nominal(FittedGblTrajectory f, HelicalTrackFit atIP, double bfield) {
        if (atIP.curvature() == 0.) return null;   // TrackUtils.getParametersAtNewRefPoint fails on straight helices
        Pair<double[], SymmetricMatrix> pc = f.getCorrectedPerigeeParameters(atIP, 1, bfield);
        if (pc == null) return null;
        double[] out = new double[20];
        for (int i = 0; i < 5; i++) out[i] = pc.getFirst()[i];
        int n = 5;
        for (int i = 0; i < 5; i++)
            for (int j = 0; j <= i; j++) out[n++] = pc.getSecond().e(i, j);
        return out;
    }

    /** {hit chi2, kink chi2}: the measurement and scatterer parts of the fit's chi2 (dw: GBL down-weighting, 1 here). */
    public static double[] chi2Split(FittedGblTrajectory f) {
        double[] out = new double[2];
        GblTrajectory t = f.get_traj();
        for (Integer label : f.getSensorMap().keySet()) {
            int[] nd = new int[1];
            List<Double> res = new ArrayList<Double>(), err = new ArrayList<Double>(),
                    resErr = new ArrayList<Double>(), dw = new ArrayList<Double>();
            t.getMeasResults(label, nd, res, err, resErr, dw);
            for (int i = 0; i < nd[0]; i++) out[0] += dw.get(i) * Math.pow(res.get(i) / err.get(i), 2);
            Vector kRes = new Vector(2), kErr = new Vector(2), kResErr = new Vector(2), kDw = new Vector(2);
            t.getScatResults(label, nd, kRes, kErr, kResErr, kDw);
            for (int i = 0; i < nd[0]; i++) out[1] += kDw.get(i) * Math.pow(kRes.get(i) / kErr.get(i), 2);
        }
        return out;
    }

    /**
     * Millepede ID -> {lambda kink, phi kink, theta0} at every site (holes too): the fitted total kinks (minus the kink
     * residuals, inverse of GblUnbiasedResiduals.referenceKinks) and the scattering prior width. The kinks at the first
     * site (absorbed by the free reference point) and the last site (none in GBL) are structural zeros: NONE.
     */
    public static Map<Integer, double[]> sites(FittedGblTrajectory f, List<GBLStripClusterData> strips) {
        Map<Integer, GBLStripClusterData> byId = new HashMap<Integer, GBLStripClusterData>();
        for (GBLStripClusterData s : strips) byId.put(s.getId(), s);
        int firstLabel = Collections.min(f.getSensorMap().keySet()), lastLabel = Collections.max(f.getSensorMap().keySet());
        Map<Integer, double[]> out = new TreeMap<Integer, double[]>();
        for (Map.Entry<Integer, Integer> e : f.getSensorMap().entrySet()) {
            GBLStripClusterData s = byId.get(e.getValue());
            double[] site = {NONE, NONE, s.getScatterAngle()};
            int[] nd = new int[1];
            Vector kRes = new Vector(2), kErr = new Vector(2), kResErr = new Vector(2), kDw = new Vector(2);
            f.get_traj().getScatResults(e.getKey(), nd, kRes, kErr, kResErr, kDw);
            if (nd[0] == 2 && e.getKey() != firstLabel && e.getKey() != lastLabel) {
                site[0] = -kRes.get(0);
                site[1] = -kRes.get(1);
            }
            out.put(e.getValue(), site);
        }
        return out;
    }
}
