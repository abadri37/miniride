-- Sample riders and drivers for local testing.
-- Drivers start OFFLINE; they go AVAILABLE when the driver simulator connects (Step 5).

INSERT INTO riders (id, name, phone) VALUES
  ('rider-1', 'Priya',  '+91-90000-00001'),
  ('rider-2', 'Arjun',  '+91-90000-00002'),
  ('rider-3', 'Meena',  '+91-90000-00003');

INSERT INTO drivers (id, name, phone, vehicle_number, vehicle_type, rating) VALUES
  ('driver-1', 'Ravi',     '+91-80000-00001', 'TN01AB1001', 'CAR',  4.8),
  ('driver-2', 'Suresh',   '+91-80000-00002', 'TN01AB1002', 'CAR',  4.6),
  ('driver-3', 'Karthik',  '+91-80000-00003', 'TN02CD2001', 'AUTO', 4.7),
  ('driver-4', 'Lakshmi',  '+91-80000-00004', 'TN02CD2002', 'AUTO', 4.9),
  ('driver-5', 'Vignesh',  '+91-80000-00005', 'TN03EF3001', 'BIKE', 4.5),
  ('driver-6', 'Anitha',   '+91-80000-00006', 'TN03EF3002', 'BIKE', 4.8);
