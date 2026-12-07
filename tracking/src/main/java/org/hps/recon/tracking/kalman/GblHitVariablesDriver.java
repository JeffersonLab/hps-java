package org.hps.recon.tracking.kalman;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;

import hep.physics.vec.BasicHep3Vector;

import org.hps.recon.tracking.CoordinateTransformations;
import org.hps.recon.tracking.MaterialSupervisor;
import org.hps.recon.tracking.MaterialSupervisor.ScatteringDetectorVolume;
import org.hps.recon.tracking.MaterialSupervisor.SiStripPlane;
import org.hps.recon.tracking.TrackHitInfoData;
import org.hps.recon.tracking.TrackResidualsData;
import org.hps.recon.tracking.TrackStateUtils;
import org.hps.recon.tracking.TrackSwapRobustData;
import org.hps.recon.tracking.TrackUtils;
import org.hps.recon.tracking.gbl.FittedGblTrajectory;
import org.hps.recon.tracking.gbl.GBLStripClusterData;
import org.hps.recon.tracking.gbl.GblHitVariables;
import org.hps.recon.tracking.gbl.GblUnbiasedResiduals;
import org.hps.recon.tracking.gbl.GblUnbiasedResidualsDriver;
import org.hps.recon.tracking.gbl.KalmanToGBLDriver;
import org.lcsim.detector.tracker.silicon.HpsSiSensor;
import org.lcsim.event.EventHeader;
import org.lcsim.event.GenericObject;
import org.lcsim.event.LCRelation;
import org.lcsim.event.RawTrackerHit;
import org.lcsim.event.ReconstructedParticle;
import org.lcsim.event.Track;
import org.lcsim.event.TrackState;
import org.lcsim.event.TrackerHit;
import org.lcsim.event.base.BaseLCRelation;
import org.lcsim.fit.helicaltrack.HelicalTrackFit;
import org.lcsim.geometry.Detector;
import org.lcsim.geometry.FieldMap;
import org.lcsim.util.Driver;

/**
 * Post-V0 hit-level variables of the Kalman tracks from the GBL fit with the Kalman kinks (GblHitVariables).
 * All tracks: KFHitInfo (hit time, raw charge, strips, shared, sigma; GBL chi2/ndf and its hit/kink split; GBL perigee
 * and covariance). V0-leg tracks: KFSwapRobust (hit-swap gain, K = d(perigee)/d(meas), leave-one-out perigee shifts and
 * dchi2 split, per-hit status, per-site fitted kinks, best-swap shifts; swap candidates if writeSwapCandidates). Also
 * KFGblUnbiasRes if absent (writeResiduals). Runs after the V0 driver in recon, or on a recon slcio with the hit
 * collections, strip data and kinks.
 */
public class GblHitVariablesDriver extends Driver {

    private String trackCollectionName = "KalmanFullTracks";
    private String[] v0CollectionNames = {"UnconstrainedV0Candidates_KF", "TargetConstrainedV0Candidates_KF",
            "BeamspotConstrainedV0Candidates_KF"};
    private String stripRelationsName = "KFGBLStripClusterDataRelations";
    private String xKinkRelationsName = "KFXKinkRelations";
    private String zKinkRelationsName = "KFZKinkRelations";
    private String fittedHitsName = "SVTFittedRawTrackerHits";
    private String residualsCollectionName = "KFGblUnbiasRes";
    private String hitInfoCollectionName = "KFHitInfo";
    private String swapRobustCollectionName = "KFSwapRobust";
    private boolean writeResiduals = true;
    private boolean writeSwapCandidates = false;
    private int siHitsLimit = -1;

    private KalmanInterface KI;
    private FieldMap fieldMap;
    private double bfac, bfield;
    private long nEvents, nTracks, nNoStrips, nLegs, nLegsDone, nLegsMissing, nOwnMismatch, nCands;
    private final long[] nStatus = new long[6];   // leg hits by GblHitVariables status
    private double time;

    public void setTrackCollectionName(String input) {
        trackCollectionName = input;
    }

    public void setV0CollectionNames(String[] input) {
        v0CollectionNames = input;
    }

    public void setFittedHitsName(String input) {
        fittedHitsName = input;
    }

    public void setWriteResiduals(boolean input) {
        writeResiduals = input;
    }

    public void setWriteSwapCandidates(boolean input) {
        writeSwapCandidates = input;
    }

    public void setSiHitsLimit(int input) {
        siHitsLimit = input;
    }

    @Override
    protected void detectorChanged(Detector det) {
        bfield = Math.abs(TrackUtils.getBField(det).magnitude());
        bfac = org.lcsim.constants.Constants.fieldConversion * bfield;
        fieldMap = det.getFieldMap();
        // Kalman modules only to fill the hits in the frame of the strip data (geometry as KalmanPatRecDriver)
        MaterialSupervisor materials = new MaterialSupervisor();
        materials.buildModel(det);
        ArrayList<SiStripPlane> planes = new ArrayList<SiStripPlane>();
        for (ScatteringDetectorVolume vol : materials.getMaterialVolumes()) planes.add((SiStripPlane) vol);
        KI = new KalmanInterface(false, new KalmanParams(), det.getFieldMap());
        KI.setSiHitsLimit(siHitsLimit);
        KI.createSiModules(planes);
    }

    // millepede ID of a strip hit's sensor
    private static int mpid(TrackerHit h) {
        return ((HpsSiSensor) ((RawTrackerHit) h.getRawHits().get(0)).getDetectorElement()).getMillepedeId();
    }

    @Override
    protected void process(EventHeader event) {
        if (!event.hasCollection(Track.class, trackCollectionName)) return;
        long t0 = System.nanoTime();
        nEvents++;
        List<Track> tracks = event.get(Track.class, trackCollectionName);
        Map<Track, List<GBLStripClusterData>> strips = new IdentityHashMap<Track, List<GBLStripClusterData>>();
        if (event.hasCollection(LCRelation.class, stripRelationsName))
            for (LCRelation r : event.get(LCRelation.class, stripRelationsName))   // track -> strip data
                strips.computeIfAbsent((Track) r.getFrom(), t -> new ArrayList<GBLStripClusterData>())
                        .add(new GBLStripClusterData((GenericObject) r.getTo()));
        Map<Track, Map<Integer, Double>> phiK = event.hasCollection(LCRelation.class, xKinkRelationsName)
                ? GblUnbiasedResidualsDriver.kinks(event.get(LCRelation.class, xKinkRelationsName))
                : new HashMap<Track, Map<Integer, Double>>();
        Map<Track, Map<Integer, Double>> lamK = event.hasCollection(LCRelation.class, zKinkRelationsName)
                ? GblUnbiasedResidualsDriver.kinks(event.get(LCRelation.class, zKinkRelationsName))
                : new HashMap<Track, Map<Integer, Double>>();

        // every strip hit per sensor, in the Kalman frame of the strip data; key 100 * half + millepede ID
        Map<Integer, List<Measurement>> sensorHits = new HashMap<Integer, List<Measurement>>();
        KI.clearInterface();
        if (KI.fillAllMeasurements(event))
            for (SiModule mod : KI.getSiModuleList())
                for (Measurement m : mod.hits)
                    sensorHits.computeIfAbsent(100 * mod.topBottom + mpid(KI.getHpsHit(m)), k -> new ArrayList<Measurement>())
                            .add(m);

        List<LCRelation> fits = new ArrayList<LCRelation>();
        if (event.hasCollection(LCRelation.class, fittedHitsName)) fits = event.get(LCRelation.class, fittedHitsName);
        Map<RawTrackerHit, LCRelation> firstFit = GblHitVariables.firstFits(fits);
        Map<TrackerHit, Integer> nUse = GblHitVariables.hitUse(tracks);
        Map<Track, SortedMap<Integer, double[]>> info = GblHitVariables.hitInfo(tracks, firstFit, nUse);

        // V0-leg tracks, by identity
        Set<Track> legs = Collections.newSetFromMap(new IdentityHashMap<Track, Boolean>());
        for (String name : v0CollectionNames)
            if (event.hasCollection(ReconstructedParticle.class, name))
                for (ReconstructedParticle v0 : event.get(ReconstructedParticle.class, name))
                    for (ReconstructedParticle d : v0.getParticles())
                        if (!d.getTracks().isEmpty()) legs.add(d.getTracks().get(0));
        Set<Track> inColl = Collections.newSetFromMap(new IdentityHashMap<Track, Boolean>());
        inColl.addAll(tracks);
        for (Track leg : legs) if (!inColl.contains(leg)) nLegsMissing++;

        boolean doRes = writeResiduals && !event.hasCollection(TrackResidualsData.class, residualsCollectionName);
        List<TrackResidualsData> resOut = new ArrayList<TrackResidualsData>();
        List<TrackHitInfoData> infoOut = new ArrayList<TrackHitInfoData>();
        List<TrackSwapRobustData> srOut = new ArrayList<TrackSwapRobustData>();
        List<LCRelation> resRel = new ArrayList<LCRelation>(), infoRel = new ArrayList<LCRelation>(),
                srRel = new ArrayList<LCRelation>();
        for (Track trk : tracks) {
            nTracks++;
            int volume = trk.getTrackStates().get(0).getTanLambda() < 0 ? 1 : 0;   // as KalmanPatRecDriver
            List<GBLStripClusterData> s = strips.get(trk);
            Map<Integer, Double> pk = phiK.getOrDefault(trk, new HashMap<Integer, Double>());
            Map<Integer, Double> lk = lamK.getOrDefault(trk, new HashMap<Integer, Double>());
            TrackState ip = TrackStateUtils.getTrackStateAtIP(trk);
            HelicalTrackFit atIP = null;
            double bTarget = bfield;   // |B| at the AtTarget point: the field of its omega convention
            double firstHitArc = -1.;  // AtTarget point to first hit (AtFirstHit state point); -1 = unknown
            if (ip != null) {
                atIP = TrackUtils.getHTF(ip);
                double[] rp = ip.getReferencePoint();
                bTarget = fieldMap.getField(CoordinateTransformations.transformVectorToDetector(
                        new BasicHep3Vector(rp[0], rp[1], rp[2]))).magnitude();
                for (TrackState st : trk.getTrackStates()) {
                    if (st.getLocation() != TrackState.AtFirstHit) continue;
                    double[] rf = st.getReferencePoint();
                    firstHitArc = Math.sqrt((rf[0] - rp[0]) * (rf[0] - rp[0]) + (rf[1] - rp[1]) * (rf[1] - rp[1])
                            + (rf[2] - rp[2]) * (rf[2] - rp[2]));
                }
            }
            Map<Integer, double[]> res = null;
            FittedGblTrajectory[] fit = new FittedGblTrajectory[1];
            Map<Integer, Double> sigma = new HashMap<Integer, Double>();
            List<GBLStripClusterData> prepared = null;
            if (s == null) {
                nNoStrips++;
            } else {
                Collections.sort(s, KalmanToGBLDriver.arcLComparator);
                // true first arc: the fit's label 1 is then the AtTarget point (residuals unchanged)
                prepared = GblHitVariables.copyWithFirstArc(s, firstHitArc);
                res = GblUnbiasedResiduals.compute(prepared, pk, lk, bfac, fit);
                if (doRes) {
                    TrackResidualsData d = GblUnbiasedResiduals.toResidualsData(volume, res);
                    resOut.add(d);
                    resRel.add(new BaseLCRelation(d, trk));
                }
                for (GBLStripClusterData st : s) if (st.getScatterOnly() == 0) sigma.put(st.getId(), st.getMeasErr());
            }
            double chi2 = -1.;
            int ndf = -1;
            double[] split = null, nominal = null, ref = null;
            if (fit[0] != null) {
                chi2 = fit[0].get_chi2();
                ndf = fit[0].get_ndf();
                split = GblHitVariables.chi2Split(fit[0]);
                if (atIP != null) nominal = GblHitVariables.nominal(fit[0], atIP, bTarget);
            }
            if (ip != null) ref = ip.getReferencePoint();
            SortedMap<Integer, double[]> hitRows = new TreeMap<Integer, double[]>();
            for (Map.Entry<Integer, double[]> e : info.get(trk).entrySet()) {
                double[] row = Arrays.copyOf(e.getValue(), 5);
                row[4] = sigma.getOrDefault(e.getKey(), (double) TrackHitInfoData.NONE);
                hitRows.put(e.getKey(), row);
            }
            TrackHitInfoData hi = new TrackHitInfoData(volume, chi2, ndf, split, nominal, ref, hitRows);
            infoOut.add(hi);
            infoRel.add(new BaseLCRelation(hi, trk));

            if (!legs.contains(trk)) continue;
            nLegs++;
            if (ip == null) continue;
            if (res == null) {   // no strip data: every hit flagged
                SortedMap<Integer, double[]> rows = new TreeMap<Integer, double[]>();
                for (Integer id : info.get(trk).keySet()) {
                    double[] row = new double[16];
                    Arrays.fill(row, TrackSwapRobustData.NONE);
                    row[14] = GblHitVariables.NO_STRIP_DATA;
                    rows.put(id, row);
                    nStatus[GblHitVariables.NO_STRIP_DATA]++;
                }
                double[] swapNone = new double[TrackSwapRobustData.NF_HEAD];
                Arrays.fill(swapNone, TrackSwapRobustData.NONE);
                TrackSwapRobustData sr = new TrackSwapRobustData(volume, -1, swapNone, rows,
                        new TreeMap<Integer, double[]>(), new ArrayList<double[]>());
                srOut.add(sr);
                srRel.add(new BaseLCRelation(sr, trk));
                continue;
            }
            // other hits on each hit's sensor; the track's own hit must be there with the strip data's v 
            Map<Integer, TrackerHit> own = new HashMap<Integer, TrackerHit>();
            for (TrackerHit h : trk.getTrackerHits()) own.put(mpid(h), h);
            Map<Integer, List<double[]>> others = new HashMap<Integer, List<double[]>>();
            Map<Integer, List<TrackerHit>> otherHits = new HashMap<Integer, List<TrackerHit>>();
            Map<Integer, Double> ownMeas = new HashMap<Integer, Double>();
            for (GBLStripClusterData st : s) {
                if (st.getScatterOnly() != 0) continue;
                List<double[]> o = new ArrayList<double[]>();
                List<TrackerHit> oh = new ArrayList<TrackerHit>();
                boolean found = false;
                for (Measurement m : sensorHits.getOrDefault(100 * st.getVolume() + st.getId(),
                        Collections.<Measurement>emptyList())) {
                    TrackerHit h = KI.getHpsHit(m);
                    if (h == own.get(st.getId())) {
                        found = Math.abs(m.v - st.getMeas()) < 1e-6;
                    } else {
                        o.add(new double[] {m.v, m.sigma});
                        oh.add(h);
                    }
                }
                if (!found) nOwnMismatch++;
                others.put(st.getId(), o);
                otherHits.put(st.getId(), oh);
                ownMeas.put(st.getId(), st.getMeas());
            }
            Map<Integer, List<double[]>> road = null;
            if (writeSwapCandidates) road = new TreeMap<Integer, List<double[]>>();
            Map<Integer, double[]> swaps = GblHitVariables.swap(s, res, others, road);
            int best = -1;
            double gmax = 0.;
            for (Map.Entry<Integer, double[]> e : swaps.entrySet()) {
                if (e.getValue()[0] > gmax) {
                    gmax = e.getValue()[0];
                    best = e.getKey();
                }
            }
            double[] swapOut = new double[TrackSwapRobustData.NF_HEAD];
            Map<Integer, double[]> loo = GblHitVariables.robust(prepared, pk, lk, bfac, bTarget, atIP, res, swaps, best,
                    swapOut);

            // hit rows: {gain, altChi2, K[5], da[5], dchi2Hit, dchi2Kink, status, nOther}
            SortedMap<Integer, double[]> rows = new TreeMap<Integer, double[]>();
            for (Map.Entry<Integer, double[]> e : loo.entrySet()) {
                double[] row = new double[16];
                Arrays.fill(row, TrackSwapRobustData.NONE);
                double[] sw = swaps.get(e.getKey());
                if (sw != null) {
                    row[0] = sw[0];
                    row[1] = sw[1];
                }
                for (int i = 0; i < 12; i++) row[2 + i] = e.getValue()[1 + i];
                row[14] = e.getValue()[0];
                row[15] = others.getOrDefault(e.getKey(), Collections.<double[]>emptyList()).size();
                rows.put(e.getKey(), row);
                nStatus[(int) row[14]]++;
            }
            SortedMap<Integer, double[]> sites = new TreeMap<Integer, double[]>();
            if (fit[0] != null) sites.putAll(GblHitVariables.sites(fit[0], prepared));

            // swap candidates: {mpid, nStrips, shared, dv, sigma, time, rawCharge}
            List<double[]> cands = new ArrayList<double[]>();
            if (road != null) {
                for (Map.Entry<Integer, List<double[]>> e : road.entrySet()) {
                    for (double[] jc : e.getValue()) {
                        int j = (int) jc[0];
                        double[] v = others.get(e.getKey()).get(j);
                        double[] h = GblHitVariables.hitInfo(otherHits.get(e.getKey()).get(j), firstFit, nUse);
                        double shared = 0.;
                        if (h[3] > 0) shared = 1.;   // the candidate is on some track (never this one)
                        cands.add(new double[] {e.getKey(), h[2], shared, v[0] - ownMeas.get(e.getKey()), v[1], h[0],
                                h[1]});
                    }
                }
                nCands += cands.size();
            }
            TrackSwapRobustData sr = new TrackSwapRobustData(volume, best, swapOut, rows, sites, cands);
            srOut.add(sr);
            srRel.add(new BaseLCRelation(sr, trk));
            nLegsDone++;
        }
        if (doRes) {
            event.put(residualsCollectionName, resOut, TrackResidualsData.class, 0);
            event.put(residualsCollectionName + "Relations", resRel, LCRelation.class, 0);
        }
        event.put(hitInfoCollectionName, infoOut, TrackHitInfoData.class, 0);
        event.put(hitInfoCollectionName + "Relations", infoRel, LCRelation.class, 0);
        event.put(swapRobustCollectionName, srOut, TrackSwapRobustData.class, 0);
        event.put(swapRobustCollectionName + "Relations", srRel, LCRelation.class, 0);
        time += (System.nanoTime() - t0) * 1e-6;
    }

    @Override
    protected void endOfData() {
        System.out.format("GblHitVariablesDriver: %d events, %.2f ms/event; tracks %d (no strip data %d)%n", nEvents,
                time / Math.max(nEvents, 1), nTracks, nNoStrips);
        System.out.format("  V0 legs %d, with swap/robust %d, not in %s %d; own hit not found with the strip v %d%n",
                nLegs, nLegsDone, trackCollectionName, nLegsMissing, nOwnMismatch);
        System.out.format("  leg hits by status: ok %d, no strip data %d, fit failed %d, degenerate %d, straight %d, "
                + "perigee failed %d; swap candidates %d%n", nStatus[0], nStatus[1], nStatus[2], nStatus[3], nStatus[4],
                nStatus[5], nCands);
    }
}
