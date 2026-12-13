;   AmiJa bridge board - boot ROM
;   Copyright (C) 2026  zolfrik
;
;   This program is free software: you can redistribute it and/or modify
;   it under the terms of the GNU General Public License as published by
;   the Free Software Foundation, either version 3 of the License, or
;   (at your option) any later version.
;
;   This program is distributed in the hope that it will be useful,
;   but WITHOUT ANY WARRANTY; without even the implied warranty of
;   MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
;   GNU General Public License for more details.
;
;   You should have received a copy of the GNU General Public License
;   along with this program.  If not, see <https://www.gnu.org/licenses/>.
;
;   SPDX-License-Identifier: GPL-3.0-or-later
;
;   -------------------------------------------------------------------------
;   The bridge is a virtual Zorro II board. Its ROM holds only the glue the
;   Amiga side cannot do without: the AutoConfig diag area, a resident that
;   mounts the host volumes, and a filesystem handler that hands every DOS
;   packet to the host through the board's ports and performs the operating
;   system calls the host asks for. All filesystem logic runs on the host,
;   synchronously, inside the write to the command port.
;
;   Board layout (offsets from the board base; the ports sit below the ROM
;   so that both the ROM and the diag copy reach them with a 16-bit offset):
;     $1000  this ROM (er_InitDiagVec)
;     $0100  PTR    long, written by the 68k: address of a parameter block
;     $0104  ARG    long, written by the 68k: a second argument
;     $0108  CMD    word, written by the 68k: the command, served at once
;     $010A  RESULT word, read by the 68k: the command's result
;
;   With a CD-ROM drive the ROM also makes amijacd.device, an exec device whose
;   functions hand every call to the host the same way.
;
;   A call made by a task writes the pointer, the command and reads the result with
;   interrupts off (hostOff/hostOn): a task switch or an interrupt server calling the
;   board in between would put its own pointer in the port. The interrupt servers all
;   run on the PORTS level and do not interrupt one another.
;   -------------------------------------------------------------------------

ROM_OFF     equ $1000
P_PTR       equ $0100-ROM_OFF          ; ports relative to the ROM start
P_ARG       equ $0104-ROM_OFF
P_CMD       equ $0108-ROM_OFF
P_RESULT    equ $010A-ROM_OFF

CMD_DIAG    equ 1                       ; PTR = diag copy, ARG = ConfigDev
CMD_MOUNT   equ 2                       ; PTR = block: next mount, RESULT 0 = none
CMD_NODE    equ 3                       ; PTR = block, ARG = DeviceNode
CMD_PACKET  equ 4                       ; PTR = handler context
CMD_RESUME  equ 5                       ; PTR = handler context, call returned
CMD_IRQ     equ 6                       ; PTR = a server's is_Data: RESULT 1 = signal it
CMD_DEVICE  equ 7                       ; RESULT 1 = there is a CD-ROM drive
CMD_DEVINIT equ 8                       ; PTR = the device base just made
CMD_DEVOPEN equ 9                       ; PTR = IORequest, ARG = unit
CMD_DEVCLOSE equ 10                     ; PTR = IORequest
CMD_BEGINIO equ 11                      ; PTR = IORequest: RESULT 1 = reply it
CMD_ABORTIO equ 12                      ; PTR = IORequest: RESULT 1 = reply it
CMD_DEVIRQ  equ 13                      ; PTR = device base: RESULT 1 = Cause DEV_CAUSE(base)

; exec
LVO_MakeLibrary  equ -84
LVO_FindResident equ -96
LVO_Disable      equ -120
LVO_Enable       equ -126
LVO_AddIntServer equ -168
LVO_Cause        equ -180
LVO_AllocMem     equ -198
LVO_FindTask     equ -294
LVO_Wait         equ -318
LVO_Signal       equ -324
LVO_PutMsg       equ -366
LVO_GetMsg       equ -372
LVO_ReplyMsg     equ -378
LVO_CloseLibrary equ -414
LVO_AddDevice    equ -432
LVO_OpenLibrary  equ -552
; expansion
LVO_MakeDosNode  equ -144

pr_MsgPort  equ 92

; Handler context, on the handler's stack (all longs):
;   0 packet   4 port   8 op   12 reply port / library base
;   16 message / LVO   20 d0  24 d1  28 d2  32 d3  36 a0  40 a1  44 a2
;   48 call result     52 dos.library base   56 memory pool
;   60 extra signal mask (a removable volume's media change), set by the host
; A packet of 0 is a media event: the extra signal arrived.
CTX_SIZE    equ 64
POOL_SIZE   equ 16384                   ; locks and the volume node
OP_NONE     equ 0
OP_REPLY    equ 1
OP_CALL     equ 2

; Mount block, on the resident's stack: the MakeDosNode parameter packet
; (names, unit, flags, DosEnvec) and, after CMD_NODE, the AddBootNode
; arguments. 256 bytes; the host writes the names inside it.
BLK_SIZE    equ 256

; Device base: the Library, an Interrupt (the PORTS server) at 34, the interrupt to
; cause at 56, the NSD command list from 60. The host fills it in at CMD_DEVINIT.
DEV_SIZE    equ 108
DEV_INT     equ 34
DEV_CAUSE   equ 56

            org 0

romStart:
; --- DiagArea ---------------------------------------------------------------
diagArea:
            dc.b    $90,0                   ; DAC_WORDWIDE|DAC_CONFIGTIME
            dc.w    diagEnd-diagArea        ; da_Size
            dc.w    diagPoint-diagArea      ; da_DiagPoint
            dc.w    bootPoint-diagArea      ; da_BootPoint
            dc.w    romName-diagArea        ; da_Name
            dc.w    0,0

; Resident tag. MatchTag and EndSkip point into the RAM copy of the diag area
; and the other pointers into the board: the host fills them in at CMD_DIAG.
romTag:
            dc.w    $4AFC                   ; RTC_MATCHWORD
            dc.l    0                       ; rt_MatchTag
            dc.l    0                       ; rt_EndSkip
            dc.b    1                       ; rt_Flags = RTF_COLDSTART
            dc.b    1                       ; rt_Version
            dc.b    3                       ; rt_Type = NT_DEVICE
            dc.b    20                      ; rt_Pri
            dc.l    0                       ; rt_Name
            dc.l    0                       ; rt_IdString
            dc.l    0                       ; rt_Init

; Called by expansion.library in the RAM copy: a0 = board, a2 = copy,
; a3 = ConfigDev.
diagPoint:
            move.l  a2,$0100(a0)
            move.l  a3,$0104(a0)
            move.w  #CMD_DIAG,$0108(a0)
            moveq   #1,d0
            rts

; Boot from a mounted volume: start dos.library.
bootPoint:
            lea     dosName(pc),a1
            jsr     LVO_FindResident(a6)
            move.l  d0,a0
            move.l  22(a0),a0               ; rt_Init
            jmp     (a0)

dosName:    dc.b    'dos.library',0
romName:    dc.b    'amijabridge',0
            even
diagEnd:

; --- Resident init: mount every host volume ---------------------------------
romInit:
            movem.l d2-d7/a2-a6,-(sp)
            lea     romStart(pc),a5
            lea     -BLK_SIZE(sp),sp
            move.l  sp,a4
            lea     expName(pc),a1
            moveq   #0,d0
            jsr     LVO_OpenLibrary(a6)
            tst.l   d0
            beq     initDone
            move.l  d0,a3                   ; ExpansionBase
mountNext:
            bsr     hostOff
            move.l  a3,P_ARG(a5)
            move.l  a4,P_PTR(a5)
            move.w  #CMD_MOUNT,P_CMD(a5)
            move.w  P_RESULT(a5),d7
            bsr     hostOn
            tst.w   d7
            beq     mountEnd
            move.l  a3,a6
            move.l  a4,a0
            jsr     LVO_MakeDosNode(a6)
            move.l  $4.w,a6
            bsr     hostOff
            move.l  d0,P_ARG(a5)
            move.l  a4,P_PTR(a5)
            move.w  #CMD_NODE,P_CMD(a5)
            move.w  P_RESULT(a5),d7
            bsr     hostOn
            tst.w   d7
            beq     mountNext
            ; block: 0 boot priority, 4 flags, 8 DeviceNode, 12 ConfigDev, 16 LVO
            move.l  a3,a6
            move.l  0(a4),d0
            move.l  4(a4),d1
            move.l  8(a4),a0
            move.l  12(a4),a1
            move.l  16(a4),d7
            jsr     0(a6,d7.l)              ; AddBootNode or AddDosNode
            move.l  $4.w,a6
            bra     mountNext
mountEnd:
            move.l  a3,a1
            jsr     LVO_CloseLibrary(a6)
            bsr     hostOff
            move.w  #CMD_DEVICE,P_CMD(a5)
            move.w  P_RESULT(a5),d7
            bsr     hostOn
            tst.w   d7
            beq     initDone
            lea     devVectors(pc),a0
            suba.l  a1,a1
            suba.l  a2,a2
            move.l  #DEV_SIZE,d0
            moveq   #0,d1
            jsr     LVO_MakeLibrary(a6)
            tst.l   d0
            beq     initDone
            move.l  d0,a2
            bsr     hostOff
            move.l  a2,P_PTR(a5)
            move.w  #CMD_DEVINIT,P_CMD(a5)
            bsr     hostOn
            move.l  a2,a1
            jsr     LVO_AddDevice(a6)
            lea     DEV_INT(a2),a1
            moveq   #3,d0                   ; INTB_PORTS
            jsr     LVO_AddIntServer(a6)
initDone:
            lea     BLK_SIZE(sp),sp
            movem.l (sp)+,d2-d7/a2-a6
            moveq   #0,d0
            rts

expName:    dc.b    'expansion.library',0
            even

; --- Handler segment ----------------------------------------------------------
; A fake seglist: the DeviceNode's dn_SegList is the BPTR of handlerSegNext.
            align   4
handlerSeg:
            dc.l    16                      ; segment size
handlerSegNext:
            dc.l    0                       ; next segment: none
            bra     handler

; --- Handler process ---------------------------------------------------------
handler:
            move.l  $4.w,a6
            lea     romStart(pc),a5
            suba.l  a1,a1
            jsr     LVO_FindTask(a6)
            move.l  d0,a4
            lea     pr_MsgPort(a4),a3
            lea     -CTX_SIZE(sp),sp
            clr.l   60(sp)
            lea     dosName(pc),a1
            moveq   #0,d0
            jsr     LVO_OpenLibrary(a6)
            move.l  d0,52(sp)
            move.l  #POOL_SIZE,d0
            move.l  #$10001,d1              ; MEMF_PUBLIC|MEMF_CLEAR
            jsr     LVO_AllocMem(a6)
            move.l  d0,56(sp)
hWait:
            moveq   #0,d0
            moveq   #0,d1
            move.b  15(a3),d1               ; mp_SigBit
            bset    d1,d0
            or.l    60(sp),d0
            jsr     LVO_Wait(a6)
            and.l   60(sp),d0
            beq     hGet
            clr.l   (sp)                    ; no packet: a media event
            move.l  a3,4(sp)
            bsr     hostOff
            move.l  sp,P_PTR(a5)
            move.w  #CMD_PACKET,P_CMD(a5)
            bsr     hostOn
            bra     hDispatch
hGet:
            move.l  a3,a0
            jsr     LVO_GetMsg(a6)
            tst.l   d0
            beq     hWait
            move.l  d0,a1
            move.l  10(a1),(sp)             ; ln_Name = the DosPacket
            move.l  a3,4(sp)
            bsr     hostOff
            move.l  sp,P_PTR(a5)
            move.w  #CMD_PACKET,P_CMD(a5)
            bsr     hostOn
hDispatch:
            move.l  8(sp),d0
            cmp.l   #OP_REPLY,d0
            beq     hReply
            cmp.l   #OP_CALL,d0
            beq     hCall
            bra     hGet
hReply:
            move.l  12(sp),a0
            move.l  16(sp),a1
            jsr     LVO_PutMsg(a6)
            bra     hGet
hCall:
            movem.l 20(sp),d0-d3/a0-a2
            move.l  a6,-(sp)
            move.l  16(sp),a6               ; library base (12 + 4)
            move.l  20(sp),d7               ; LVO (16 + 4)
            jsr     0(a6,d7.l)
            move.l  (sp)+,a6
            move.l  d0,48(sp)
            bsr     hostOff
            move.l  sp,P_PTR(a5)
            move.w  #CMD_RESUME,P_CMD(a5)
            bsr     hostOn
            bra     hDispatch

; --- PORTS interrupt server of a removable volume -------------------------------
; a1 = is_Data (0 task, 4 signal mask). The host says whether the change it raised the
; interrupt for belongs to this server; the server then signals the handler process.
intServer:
            lea     romStart(pc),a0
            move.l  a1,P_PTR(a0)
            move.w  #CMD_IRQ,P_CMD(a0)
            tst.w   P_RESULT(a0)
            beq     intDone
            move.l  a6,-(sp)
            move.l  $4.w,a6
            move.l  4(a1),d0
            move.l  (a1),a1
            jsr     LVO_Signal(a6)
            move.l  (sp)+,a6
intDone:
            moveq   #0,d0
            rts

; --- amijacd.device -------------------------------------------------------------
; MakeLibrary's vector table, offsets from the table: Open, Close, Expunge, ExtFunc,
; BeginIO, AbortIO.
devVectors:
            dc.w    -1
            dc.w    devOpen-devVectors
            dc.w    devClose-devVectors
            dc.w    devNull-devVectors
            dc.w    devNull-devVectors
            dc.w    devBeginIO-devVectors
            dc.w    devAbortIO-devVectors
            dc.w    -1

; Open: a1 = IORequest, d0 = unit. The host sets io_Error.
devOpen:
            bsr     hostOff
            lea     romStart(pc),a0
            move.l  a1,P_PTR(a0)
            move.l  d0,P_ARG(a0)
            move.w  #CMD_DEVOPEN,P_CMD(a0)
            bra     hostOn

; Close: a1 = IORequest. No segment to unload.
devClose:
            bsr     hostOff
            lea     romStart(pc),a0
            move.l  a1,P_PTR(a0)
            move.w  #CMD_DEVCLOSE,P_CMD(a0)
            bsr     hostOn
devNull:
            moveq   #0,d0
            rts

; BeginIO: a1 = IORequest, served by the host at once; replied unless it was quick or
; the device keeps it.
devBeginIO:
            bsr     hostOff
            lea     romStart(pc),a0
            move.l  a1,P_PTR(a0)
            move.w  #CMD_BEGINIO,P_CMD(a0)
            move.w  P_RESULT(a0),d0
            bsr     hostOn
            tst.w   d0
            beq     devReplied
devReply:
            move.l  a6,-(sp)
            move.l  $4.w,a6
            jsr     LVO_ReplyMsg(a6)
            move.l  (sp)+,a6
devReplied:
            rts

; AbortIO: a1 = IORequest; a request the device kept is replied, aborted.
devAbortIO:
            bsr     hostOff
            lea     romStart(pc),a0
            move.l  a1,P_PTR(a0)
            move.w  #CMD_ABORTIO,P_CMD(a0)
            move.w  P_RESULT(a0),d0
            bsr     hostOn
            tst.w   d0
            beq     devAborted
            bsr     devReply
devAborted:
            moveq   #0,d0
            rts

; PORTS interrupt server: a1 = the device base. Causes every change interrupt the host
; has queued, one at a time.
devServer:
            move.l  a6,-(sp)
            move.l  $4.w,a6
devServerNext:
            lea     romStart(pc),a0
            move.l  a1,P_PTR(a0)
            move.w  #CMD_DEVIRQ,P_CMD(a0)
            tst.w   P_RESULT(a0)
            beq     devServerEnd
            move.l  a1,-(sp)
            move.l  DEV_CAUSE(a1),a1
            jsr     LVO_Cause(a6)
            move.l  (sp)+,a1
            bra     devServerNext
devServerEnd:
            move.l  (sp)+,a6
            moveq   #0,d0
            rts

; Interrupts off and on again around a host call made by a task; every register kept.
hostOff:
            move.l  a6,-(sp)
            move.l  $4.w,a6
            jsr     LVO_Disable(a6)
            move.l  (sp)+,a6
            rts
hostOn:
            move.l  a6,-(sp)
            move.l  $4.w,a6
            jsr     LVO_Enable(a6)
            move.l  (sp)+,a6
            rts

devName:    dc.b    'amijacd.device',0
idString:   dc.b    'amijabridge 1.2 (8.12.2026)',13,10,0
            even

; --- Symbol table for the host: the last 40 bytes of the ROM ------------------
            dc.l    romTag,romInit,handlerSegNext,romName,idString,diagEnd,intServer
            dc.l    devServer,devName
            dc.b    'AJBR'
romEnd:
