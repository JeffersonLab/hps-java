package org.hps.recon.tracking;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;

import org.lcsim.event.GenericObject;

/**
 * Per-track hit information and GBL fit (KFHitInfo), keyed by millepede ID.
 * ints = [version, volume, (mpid, nStrips, shared)...]. shared = 1 if the hit is also on another track of the collection.
 * floats = [gblChi2, gblNdf, chi2Hit, chi2Kink, a[5], C[15], ref[3], (time, rawCharge, sigma)...]:
 * a = GBL perigee (d0, phi0, omega, z0, tanl) at reference point ref, C its covariance (lower triangle, LCIO order),
 * sigma = the hit's measurement error in the fit; NONE where unavailable.
 */
public class TrackHitInfoData implements GenericObject {

    public static final int VERSION = 1;
    public static final int NI_HEAD = 2, NI_HIT = 3, NF_HEAD = 27, NF_HIT = 3;
    public static final float NONE = -999f;

    private final List<Integer> ints = new ArrayList<Integer>();
    private final List<Float> floats = new ArrayList<Float>();

    /**
     * chi2Split = {chi2Hit, chi2Kink}, nominal = {a[5], C[15]}, ref = reference point of a (each may be null);
     * hits: millepede ID -> {time, rawCharge, nStrips, shared, sigma}.
     */
    public TrackHitInfoData(int trackerVolume, double gblChi2, int gblNdf, double[] chi2Split, double[] nominal,
            double[] ref, SortedMap<Integer, double[]> hits) {
        ints.add(VERSION);
        ints.add(trackerVolume);
        floats.add((float) gblChi2);
        floats.add((float) gblNdf);
        addOrNone(chi2Split, 2);
        addOrNone(nominal, 20);
        addOrNone(ref, 3);
        for (Map.Entry<Integer, double[]> e : hits.entrySet()) {
            double[] h = e.getValue();
            ints.add(e.getKey());
            ints.add((int) h[2]);
            ints.add((int) h[3]);
            floats.add((float) h[0]);
            floats.add((float) h[1]);
            floats.add((float) h[4]);
        }
    }

    private void addOrNone(double[] v, int n) {
        for (int i = 0; i < n; i++) {
            if (v == null) floats.add(NONE);
            else floats.add((float) v[i]);
        }
    }

    public TrackHitInfoData(GenericObject o) {
        for (int i = 0; i < o.getNInt(); i++) ints.add(o.getIntVal(i));
        for (int i = 0; i < o.getNFloat(); i++) floats.add(o.getFloatVal(i));
    }

    public int getVersion() { return ints.get(0); }
    public int getVolume() { return ints.get(1); }
    public float getGblChi2() { return floats.get(0); }
    public int getGblNdf() { return Math.round(floats.get(1)); }
    public int getNHits() { return (ints.size() - NI_HEAD) / NI_HIT; }
    public int getMpid(int i) { return ints.get(NI_HEAD + NI_HIT * i); }
    public int getNStrips(int i) { return ints.get(NI_HEAD + NI_HIT * i + 1); }
    public boolean isShared(int i) { return ints.get(NI_HEAD + NI_HIT * i + 2) != 0; }
    public float getTime(int i) { return floats.get(NF_HEAD + NF_HIT * i); }
    public float getRawCharge(int i) { return floats.get(NF_HEAD + NF_HIT * i + 1); }
    public float getSigma(int i) { return floats.get(NF_HEAD + NF_HIT * i + 2); }
    public float getChi2Hit() { return floats.get(2); }
    public float getChi2Kink() { return floats.get(3); }
    public float getPerigee(int k) { return floats.get(4 + k); }    // k = 0..4: d0, phi0, omega, z0, tanl
    public float getCov(int k) { return floats.get(9 + k); }        // k = 0..14, lower triangle
    public float getRefPoint(int k) { return floats.get(24 + k); }  // k = 0..2

    @Override
    public double getDoubleVal(int index) { throw new IndexOutOfBoundsException("TrackHitInfoData has no doubles"); }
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
