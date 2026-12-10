package org.hps.recon.tracking;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;

import org.lcsim.event.GenericObject;

/**
 * Per-track hit-swap and leave-one-out quantities from the GBL fit (KFSwapRobust, stored only for V0 legs), keyed by millepede ID.
 * Includes also per-site gbl kinks and priors, which are stored only for V0 legs.
 * ints = [version, volume, bestSwapMpid, nHit, nSite, nCand, (mpid, status, nOther) x nHit, (mpid) x nSite,
 *         (mpid, nStrips, shared) x nCand];
 * floats = [swapDa[5], swapDchi2, swapSigma, (gain, altChi2, K[5], da[5], dchi2Hit, dchi2Kink) x nHit,
 *           (kinkLambda, kinkPhi, theta0) x nSite, (dv, sigma, time, rawCharge) x nCand].
 * gain = dchi2 - min_j chi2_j over the other hits on the sensor (nOther of them); K = d(perigee)/d(meas); da = perigee
 * (d0, phi0, omega, z0, tanl) change when the hit is removed, dchi2Hit/Kink its measurement and kink parts; status as
 * GblHitVariables; sites = every site (holes too): fitted kinks and scattering prior width; candidates = other hits
 * with chi2_j < GblHitVariables.CAND_CHI2, dv = v_j - m. Best swap: perigee change swapDa, chi2 change and the
 * swapped-in hit's sigma. NONE where not computable, bestSwapMpid = -1 if none.
 */
public class TrackSwapRobustData implements GenericObject {

    public static final int VERSION = 1;
    public static final float NONE = -999.f;
    public static final int NI_HEAD = 6, NI_HIT = 3, NI_CAND = 3, NF_HEAD = 7, NF_HIT = 14, NF_SITE = 3, NF_CAND = 4;

    private final List<Integer> ints = new ArrayList<Integer>();
    private final List<Float> floats = new ArrayList<Float>();

    /**
     * swapOut = {da[5], dchi2, sigma} of the best swap; hits: millepede ID -> {gain, altChi2, K[5], da[5], dchi2Hit,
     * dchi2Kink, status, nOther}; sites: millepede ID -> {kinkLambda, kinkPhi, theta0}; cands: {mpid, nStrips, shared,
     * dv, sigma, time, rawCharge} (may be empty).
     */
    public TrackSwapRobustData(int trackerVolume, int bestSwapMpid, double[] swapOut, SortedMap<Integer, double[]> hits,
            SortedMap<Integer, double[]> sites, List<double[]> cands) {
        ints.add(VERSION);
        ints.add(trackerVolume);
        ints.add(bestSwapMpid);
        ints.add(hits.size());
        ints.add(sites.size());
        ints.add(cands.size());
        for (int i = 0; i < NF_HEAD; i++) floats.add((float) swapOut[i]);
        for (Map.Entry<Integer, double[]> e : hits.entrySet()) {
            double[] h = e.getValue();
            ints.add(e.getKey());
            ints.add((int) h[14]);
            ints.add((int) h[15]);
            for (int i = 0; i < 14; i++) floats.add((float) h[i]);
        }
        for (Map.Entry<Integer, double[]> e : sites.entrySet()) {
            ints.add(e.getKey());
            for (int i = 0; i < NF_SITE; i++) floats.add((float) e.getValue()[i]);
        }
        for (double[] c : cands) {
            for (int i = 0; i < 3; i++) ints.add((int) c[i]);
            for (int i = 3; i < 7; i++) floats.add((float) c[i]);
        }
    }

    public TrackSwapRobustData(GenericObject o) {
        for (int i = 0; i < o.getNInt(); i++) ints.add(o.getIntVal(i));
        for (int i = 0; i < o.getNFloat(); i++) floats.add(o.getFloatVal(i));
    }

    public int getVersion() { return ints.get(0); }
    public int getVolume() { return ints.get(1); }
    public int getBestSwapMpid() { return ints.get(2); }
    public float getSwapDa(int k) { return floats.get(k); }   // k = 0..4: d0, phi0, omega, z0, tanl
    public float getSwapDz0() { return floats.get(3); }
    public float getSwapDtanl() { return floats.get(4); }
    public float getSwapDchi2() { return floats.get(5); }
    public float getSwapSigma() { return floats.get(6); }

    // hits; k = 0..4 (d0, phi0, omega, z0, tanl)
    public int getNHits() { return ints.get(3); }
    public int getMpid(int i) { return ints.get(NI_HEAD + NI_HIT * i); }
    public int getStatus(int i) { return ints.get(NI_HEAD + NI_HIT * i + 1); }
    public int getNOther(int i) { return ints.get(NI_HEAD + NI_HIT * i + 2); }
    public float getGain(int i) { return floats.get(hitFloat(i)); }
    public float getAltChi2(int i) { return floats.get(hitFloat(i) + 1); }
    public float getK(int i, int k) { return floats.get(hitFloat(i) + 2 + k); }
    public float getDa(int i, int k) { return floats.get(hitFloat(i) + 7 + k); }
    public float getDchi2Hit(int i) { return floats.get(hitFloat(i) + 12); }
    public float getDchi2Kink(int i) { return floats.get(hitFloat(i) + 13); }

    // sites
    public int getNSites() { return ints.get(4); }
    public int getSiteMpid(int i) { return ints.get(NI_HEAD + NI_HIT * getNHits() + i); }
    public float getKinkLambda(int i) { return floats.get(siteFloat(i)); }
    public float getKinkPhi(int i) { return floats.get(siteFloat(i) + 1); }
    public float getTheta0(int i) { return floats.get(siteFloat(i) + 2); }

    // swap candidates
    public int getNCands() { return ints.get(5); }
    public int getCandMpid(int i) { return ints.get(candInt(i)); }
    public int getCandNStrips(int i) { return ints.get(candInt(i) + 1); }
    public boolean isCandShared(int i) { return ints.get(candInt(i) + 2) != 0; }
    public float getCandDv(int i) { return floats.get(candFloat(i)); }
    public float getCandSigma(int i) { return floats.get(candFloat(i) + 1); }
    public float getCandTime(int i) { return floats.get(candFloat(i) + 2); }
    public float getCandRawCharge(int i) { return floats.get(candFloat(i) + 3); }

    private int hitFloat(int i) { return NF_HEAD + NF_HIT * i; }
    private int siteFloat(int i) { return NF_HEAD + NF_HIT * getNHits() + NF_SITE * i; }
    private int candInt(int i) { return NI_HEAD + NI_HIT * getNHits() + getNSites() + NI_CAND * i; }
    private int candFloat(int i) { return NF_HEAD + NF_HIT * getNHits() + NF_SITE * getNSites() + NF_CAND * i; }

    @Override
    public double getDoubleVal(int index) { throw new IndexOutOfBoundsException("TrackSwapRobustData has no doubles"); }
    @Override
    public float getFloatVal(int index) { return floats.get(index); }
    @Override
    public int getIntVal(int index) { return ints.get(index); }
    @Override
    public int getNDouble() { return 0; }
    @Override
    public int getNFloat() { return floats.size(); }
    @Override
    public int getNInt() { return ints.size(); }
    @Override
    public boolean isFixedSize() { return false; }
}
