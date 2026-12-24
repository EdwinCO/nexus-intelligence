import { BookOpen } from 'lucide-react';

const MANUALS = [
  {
    role: 'Administrador de Plataforma (ADMIN)',
    steps: [
      'Cargar y renovar la licencia .nlic firmada con Ed25519 en "Licenciamiento y Configuracion (M00)".',
      'Definir politicas de aprobacion por ambiente (DEV 1-clic vs QA/PROD aprobacion segregada) y limites globales.',
      'Configurar el motor experto IA (simbolico offline por defecto o proveedor LLM autorizado con anonimizacion PII).',
      'Gestionar usuarios, roles y consultar el fingerprint del servidor.',
    ],
  },
  {
    role: 'Arquitecto / Disenador de Integracion (ARCHITECT)',
    steps: [
      'Registrar fuentes de datos en M01 Conexiones (PostgreSQL, Oracle, SQL Server, MySQL, REST, SOAP, Archivos) y probar conectividad.',
      'Ejecutar M02 Smart Discovery para inspeccionar tablas, relaciones y alertas de campos PII.',
      'Usar el Wizard No-Code de M03 API Factory para publicar APIs OpenAPI en menos de 3 minutos y probarlas en vivo.',
      'Disenar flujos de cruce y transformacion visual en M05 Integration Studio y simular calidad antes de desplegar.',
    ],
  },
  {
    role: 'Data Steward / Dueno de Datos (STEWARD)',
    steps: [
      'Administrar conceptos canonicos y revisar propuestas de mapeo del Sistema Experto en M04 Semantic Studio.',
      'Aprobar o rechazar solicitudes de publicacion de APIs en QA/PROD y tareas humanas en M08 Process Center.',
      'Supervisar registros rechazados en Cuarentena M07 y verificar el linaje visual en M11 Gobierno.',
    ],
  },
  {
    role: 'Operador / Auditor (OPERATOR / AUDITOR)',
    steps: [
      'Supervisar KPIs gerenciales, salud de fuentes y latencias en el Tablero y Control Tower M12.',
      'Gestionar eventos fallidos en DLQ y ejecutar replays autorizados en M06 Event Hub.',
      'Consultar la bitacora inmutable de auditoria (actor, fecha, accion, motivo, antes/despues y correlationId).',
    ],
  },
];

export default function HelpManual() {
  return (
    <div className="space-y-4">
      <div className="bg-white rounded-xl border border-slate-200 p-5 shadow-xs">
        <h2 className="text-base font-bold text-slate-900 flex items-center gap-2">
          <BookOpen className="w-4 h-4 text-blue-600" /> Manuales de Usuario por Rol (/ayuda)
        </h2>
        <p className="text-xs text-slate-500 mt-1">
          Guia operativa integrada para generar interoperabilidad gobernada sin requerir grandes expertos tecnologicos.
        </p>
      </div>
      <div className="grid grid-cols-1 md:grid-cols-2 gap-4">
        {MANUALS.map((m) => (
          <div key={m.role} className="bg-white rounded-xl border border-slate-200 p-5 shadow-xs">
            <h3 className="text-sm font-bold text-slate-900 mb-3">{m.role}</h3>
            <ol className="list-decimal list-inside space-y-2 text-xs text-slate-700">
              {m.steps.map((s, i) => (
                <li key={i}>{s}</li>
              ))}
            </ol>
          </div>
        ))}
      </div>
    </div>
  );
}
